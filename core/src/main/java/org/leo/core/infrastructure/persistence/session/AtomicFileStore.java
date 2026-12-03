package org.leo.core.infrastructure.persistence.session;

import org.leo.core.util.json.JsonUtil;
import org.springframework.stereotype.Component;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.Map;

/** 以原子替换方式保存 UTF-8 文本和 JSON，避免读到部分写入。 */
@Component
public class AtomicFileStore {

    public File writeJson(File target, Map<String, Object> data) throws Exception {
        if (data == null) throw new IllegalArgumentException("JSON 对象为空");
        return writeText(target, JsonUtil.toJsonString(data));
    }

    public File writeText(File target, String content) throws Exception {
        if (target == null) throw new IllegalArgumentException("目标文件不能为空");
        ByteBuffer bytes = StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(content == null ? "" : content));
        Path path = target.toPath().toAbsolutePath().normalize();
        Path parent = path.getParent();
        if (parent != null) Files.createDirectories(parent);
        Path temp = Files.createTempFile(parent, "." + target.getName() + ".", ".tmp");
        try {
            writeAndSync(temp, bytes);
            // 不支持原子替换时直接失败，避免以非原子写入覆盖旧文件。
            Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            return path.toFile();
        } catch (Exception | Error error) {
            try {
                Files.deleteIfExists(temp);
            } catch (Exception cleanupError) {
                error.addSuppressed(cleanupError);
            }
            throw error;
        }
    }

    private static void writeAndSync(Path temp, ByteBuffer bytes) throws IOException {
        try (FileChannel channel = FileChannel.open(temp,
                StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
            while (bytes.hasRemaining()) channel.write(bytes);
            channel.force(true);
        }
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> readJsonMap(File file) {
        Path path = requireReadPath(file);
        String content = readUtf8(path);
        if (content == null) return null;
        try {
            Object parsed = JsonUtil.fromJsonString(content, Object.class);
            if (!(parsed instanceof Map<?, ?>)) throw new IllegalArgumentException("JSON 根节点应为对象");
            return new LinkedHashMap<>((Map<String, Object>) parsed);
        } catch (RuntimeException error) {
            throw new FileStoreException(FileStoreException.Reason.INVALID_CONTENT, path, error);
        }
    }

    public String readText(File file) {
        return readUtf8(requireReadPath(file));
    }

    private static Path requireReadPath(File file) {
        if (file == null) throw new IllegalArgumentException("目标文件为空");
        return file.toPath();
    }

    private static String readUtf8(Path path) {
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (NoSuchFileException missing) {
            return null;
        } catch (CharacterCodingException error) {
            throw new FileStoreException(FileStoreException.Reason.INVALID_CONTENT, path, error);
        } catch (IOException | SecurityException error) {
            throw new FileStoreException(FileStoreException.Reason.READ_FAILED, path, error);
        }
    }
}
