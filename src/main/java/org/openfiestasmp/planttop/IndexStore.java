package org.openfiestasmp.planttop;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class IndexStore {
    private static final int MAGIC = 0x46505431;
    private static final int FORMAT = 1;
    private static final int MAX_CHUNKS = 250_000;
    private static final int MAX_CROPS_PER_CHUNK = 64;

    private final Path file;

    public IndexStore(Path file) {
        this.file = file;
    }

    public List<PlantIndex.ChunkData> load() throws IOException {
        if (!Files.exists(file)) {
            return List.of();
        }
        byte[] bytes = Files.readAllBytes(file);
        try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(bytes))) {
            if (input.readInt() != MAGIC || input.readInt() != FORMAT) {
                throw new IOException("Unsupported plant index format");
            }
            int size = input.readInt();
            if (size < 0 || size > MAX_CHUNKS) {
                throw new IOException("Invalid plant index size");
            }
            List<PlantIndex.ChunkData> result = new ArrayList<>(size);
            for (int i = 0; i < size; i++) {
                PlantIndex.ChunkKey key = new PlantIndex.ChunkKey(
                        input.readUTF(), input.readInt(), input.readInt());
                UUID ownerId = UUID.fromString(input.readUTF());
                String ownerName = input.readUTF();
                int cropCount = input.readInt();
                if (cropCount < 0 || cropCount > MAX_CROPS_PER_CHUNK) {
                    throw new IOException("Invalid crop count entry");
                }
                Map<String, Long> counts = new HashMap<>();
                for (int j = 0; j < cropCount; j++) {
                    String crop = input.readUTF();
                    long count = input.readLong();
                    if (count < 0 || counts.put(crop, count) != null) {
                        throw new IOException("Invalid crop count");
                    }
                }
                result.add(new PlantIndex.ChunkData(key, ownerId, ownerName, counts));
            }
            if (input.available() != 0) {
                throw new IOException("Trailing bytes in plant index");
            }
            return List.copyOf(result);
        } catch (IllegalArgumentException | java.io.EOFException e) {
            throw new IOException("Invalid plant index data", e);
        }
    }

    public void save(List<PlantIndex.ChunkData> rows) throws IOException {
        if (rows.size() > MAX_CHUNKS) {
            throw new IOException("Too many claim chunks to save");
        }
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (DataOutputStream output = new DataOutputStream(buffer)) {
            output.writeInt(MAGIC);
            output.writeInt(FORMAT);
            output.writeInt(rows.size());
            for (PlantIndex.ChunkData row : rows) {
                output.writeUTF(row.key().world());
                output.writeInt(row.key().x());
                output.writeInt(row.key().z());
                output.writeUTF(row.ownerId().toString());
                output.writeUTF(row.ownerName());
                if (row.counts().size() > MAX_CROPS_PER_CHUNK) {
                    throw new IOException("Too many crop types in a claim chunk");
                }
                output.writeInt(row.counts().size());
                for (Map.Entry<String, Long> entry : row.counts().entrySet()) {
                    if (entry.getValue() < 0) {
                        throw new IOException("Negative crop count");
                    }
                    output.writeUTF(entry.getKey());
                    output.writeLong(entry.getValue());
                }
            }
        }
        Files.createDirectories(file.getParent());
        Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
        Files.write(temporary, buffer.toByteArray());
        try {
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
