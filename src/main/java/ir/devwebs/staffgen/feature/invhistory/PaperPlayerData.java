package ir.devwebs.staffgen.feature.invhistory;

import org.bukkit.Bukkit;
import org.bukkit.inventory.ItemStack;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Read and replace only the inventory tags in a vanilla Paper 1.21.4 offline player file. */
final class PaperPlayerData {
    private static final long FILE_LIMIT = 4L * 1024 * 1024;
    private static final long NBT_LIMIT = 16L * 1024 * 1024;

    record Snapshot(
            Path path, byte[] bytes, Object root, String tag, Map<Integer, ItemStack> items) {}

    private final Object registry;
    private final Class<?> listType;
    private final Method read;
    private final Method write;
    private final Method accounter;
    private final Method getList;
    private final Method getSlot;
    private final Method putSlot;
    private final Method put;
    private final Method parseItem;
    private final Method saveItem;
    private final Method toBukkit;
    private final Method toMinecraft;

    /** Resolve the Paper methods once and let unsupported platforms fall back to snapshots. */
    PaperPlayerData() throws ReflectiveOperationException {
        var compound = Class.forName("net.minecraft.nbt.CompoundTag");
        var tag = Class.forName("net.minecraft.nbt.Tag");
        listType = Class.forName("net.minecraft.nbt.ListTag");
        var budget = Class.forName("net.minecraft.nbt.NbtAccounter");
        var nbt = Class.forName("net.minecraft.nbt.NbtIo");
        var item = Class.forName("net.minecraft.world.item.ItemStack");
        var provider = Class.forName("net.minecraft.core.HolderLookup$Provider");
        var craftItem = Class.forName("org.bukkit.craftbukkit.inventory.CraftItemStack");
        Object server =
                Bukkit.getServer().getClass().getMethod("getServer").invoke(Bukkit.getServer());
        registry = server.getClass().getMethod("registryAccess").invoke(server);
        read = nbt.getMethod("readCompressed", java.io.InputStream.class, budget);
        write = nbt.getMethod("writeCompressed", compound, Path.class);
        accounter = budget.getMethod("create", long.class);
        getList = compound.getMethod("getList", String.class, int.class);
        getSlot = compound.getMethod("getByte", String.class);
        putSlot = compound.getMethod("putByte", String.class, byte.class);
        put = compound.getMethod("put", String.class, tag);
        parseItem = item.getMethod("parse", provider, tag);
        saveItem = item.getMethod("save", provider);
        toBukkit = craftItem.getMethod("asBukkitCopy", item);
        toMinecraft = craftItem.getMethod("asNMSCopy", ItemStack.class);
    }

    /** Read a bounded file and preserve all tags outside the requested inventory. */
    Snapshot load(UUID player, boolean ender) throws ReflectiveOperationException, IOException {
        if (Bukkit.getWorlds().isEmpty()) return null;
        Path base = Bukkit.getWorlds().get(0).getWorldFolder().toPath().resolve("playerdata");
        Path candidate = base.resolve(player + ".dat");
        if (!Files.isRegularFile(candidate)
                || Files.isSymbolicLink(candidate)
                || Files.size(candidate) > FILE_LIMIT) return null;
        Path path = candidate.toRealPath();
        if (!path.getParent().equals(base.toRealPath())) return null;
        byte[] bytes = Files.readAllBytes(path);
        if (bytes.length > FILE_LIMIT) return null;
        Object root =
                read.invoke(
                        null, new ByteArrayInputStream(bytes), accounter.invoke(null, NBT_LIMIT));
        String key = ender ? "EnderItems" : "Inventory";
        Map<Integer, ItemStack> items = new HashMap<>();
        for (Object saved : (Iterable<?>) getList.invoke(root, key, 10)) {
            int slot = viewSlot((byte) getSlot.invoke(saved, "Slot"), ender);
            if (slot < 0) continue;
            var parsed = (Optional<?>) parseItem.invoke(null, registry, saved);
            if (parsed.isPresent())
                items.put(slot, (ItemStack) toBukkit.invoke(null, parsed.get()));
        }
        return new Snapshot(path, bytes, root, key, items);
    }

    /** Replace one slot only if the underlying save still matches the editor's last read. */
    void replace(Snapshot snapshot, int viewSlot, ItemStack item)
            throws ReflectiveOperationException, IOException {
        byte slot = dataSlot(viewSlot, snapshot.tag().equals("EnderItems"));
        if (Files.size(snapshot.path()) > FILE_LIMIT
                || !Arrays.equals(snapshot.bytes(), Files.readAllBytes(snapshot.path())))
            throw new IOException("Player data changed while being edited.");
        @SuppressWarnings("unchecked")
        var changed = (java.util.List<Object>) listType.getDeclaredConstructor().newInstance();
        for (Object saved : (Iterable<?>) getList.invoke(snapshot.root(), snapshot.tag(), 10))
            if ((byte) getSlot.invoke(saved, "Slot") != slot) changed.add(saved);
        if (item != null && !item.getType().isAir()) {
            Object encoded = saveItem.invoke(toMinecraft.invoke(null, item), registry);
            putSlot.invoke(encoded, "Slot", slot);
            changed.add(encoded);
        }
        put.invoke(snapshot.root(), snapshot.tag(), changed);
        Path staged = Files.createTempFile(snapshot.path().getParent(), "staffgen-player-", ".tmp");
        try {
            write.invoke(null, snapshot.root(), staged);
            Files.move(
                    staged,
                    snapshot.path(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    /** Translate worn armor and offhand NBT indices to their displayed slots. */
    private static int viewSlot(byte slot, boolean ender) {
        if (ender) return slot >= 0 && slot < 27 ? slot : -1;
        if (slot >= 0 && slot < 36) return slot;
        if (slot >= 100 && slot <= 103) return 139 - slot;
        return slot == -106 ? 40 : -1;
    }

    /** Translate a slot in the staff editor back into its vanilla save index. */
    private static byte dataSlot(int slot, boolean ender) {
        if (slot >= 0 && slot < (ender ? 27 : 36)) return (byte) slot;
        if (!ender && slot >= 36 && slot <= 39) return (byte) (139 - slot);
        if (!ender && slot == 40) return -106;
        throw new IllegalArgumentException("Invalid offline inventory slot.");
    }
}
