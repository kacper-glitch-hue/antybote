package pl.antybot;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.MapMeta;
import org.bukkit.map.MapCanvas;
import org.bukkit.map.MapFont;
import org.bukkit.map.MapRenderer;
import org.bukkit.map.MapView;
import org.bukkit.map.MinecraftFont;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.awt.Color;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class AntiBotPlugin extends JavaPlugin implements Listener {

    private static final class Session {
        int mapSlot = -1;          // slot hotbara z mapa, -1 = off-hand
        int origHeld;              // slot ktory gracz trzymal przed weryfikacja
        ItemStack offBackup;       // kopia przedmiotu z off-handa (jesli trzeba bylo go podmienic)
        int failures;
        BukkitTask timeout;
    }

    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();
    private final Set<UUID> verified = new HashSet<>();
    private File verifiedFile;
    private File backupDir;
    private NamespacedKey mapKey;
    private MapView mapView;
    private String phrase;

    // ================= start / stop =================

    @Override
    public void onEnable() {
        saveDefaultConfig();
        phrase = getConfig().getString("phrase", "skicube topka");
        mapKey = new NamespacedKey(this, "antibot_map");

        backupDir = new File(getDataFolder(), "backup");
        backupDir.mkdirs();

        verifiedFile = new File(getDataFolder(), "verified.yml");
        if (verifiedFile.exists()) {
            YamlConfiguration yml = YamlConfiguration.loadConfiguration(verifiedFile);
            for (String s : yml.getStringList("verified")) {
                try { verified.add(UUID.fromString(s)); } catch (IllegalArgumentException ignored) {}
            }
        }

        World w = Bukkit.getWorlds().get(0);
        mapView = Bukkit.createMap(w);
        for (var r : new ArrayList<>(mapView.getRenderers())) mapView.removeRenderer(r);
        mapView.setTrackingPosition(false);
        mapView.setUnlimitedTracking(false);
        mapView.addRenderer(new PhraseRenderer(phrase));

        Bukkit.getPluginManager().registerEvents(this, this);
        for (Player p : Bukkit.getOnlinePlayers()) startSession(p);
    }

    @Override
    public void onDisable() {
        for (Map.Entry<UUID, Session> en : new ArrayList<>(sessions.entrySet())) {
            Player p = Bukkit.getPlayer(en.getKey());
            Session s = en.getValue();
            if (s.timeout != null) s.timeout.cancel();
            if (p != null) cleanup(p, s);
        }
        sessions.clear();
    }

    // ================= mapa =================

    private static final class PhraseRenderer extends MapRenderer {
        private final String text;
        private boolean done;

        PhraseRenderer(String text) {
            super(false);
            this.text = text;
        }

        @Override
        public void render(MapView map, MapCanvas canvas, Player player) {
            if (done) return;
            done = true;

            Random rnd = new Random(1337);
            Color bg = new Color(225, 208, 165);
            for (int x = 0; x < 128; x++)
                for (int y = 0; y < 128; y++)
                    canvas.setPixelColor(x, y, bg);

            // szum, zeby mapa wygladala jak captcha
            for (int i = 0; i < 700; i++) {
                int shade = 120 + rnd.nextInt(80);
                canvas.setPixelColor(rnd.nextInt(128), rnd.nextInt(128), new Color(shade, shade - 20, shade - 50));
            }
            for (int l = 0; l < 6; l++) {
                int y1 = rnd.nextInt(128), y2 = rnd.nextInt(128);
                Color c = new Color(150 + rnd.nextInt(60), 120 + rnd.nextInt(60), 90 + rnd.nextInt(40));
                for (int x = 0; x < 128; x++) {
                    int y = y1 + (y2 - y1) * x / 127;
                    canvas.setPixelColor(x, y, c);
                    if (y + 1 < 128) canvas.setPixelColor(x, y + 1, c);
                }
            }

            // tekst, kazde slowo w osobnej linii, skalowany do mapy
            String[] lines = text.toUpperCase(Locale.ROOT).split(" ");
            MapFont font = MinecraftFont.Font;
            int maxW = 1;
            for (String line : lines) maxW = Math.max(maxW, width(font, line));
            int scale = Math.max(1, Math.min(8, 116 / maxW));
            int lineH = (font.getHeight() + 2) * scale;
            int totalH = lines.length * lineH - 2 * scale;
            int y = Math.max(0, (128 - totalH) / 2);

            for (String line : lines) {
                int x = Math.max(0, (128 - width(font, line) * scale) / 2);
                drawText(canvas, font, line, x, y, scale, Color.BLACK);
                y += lineH;
            }
        }

        private static int width(MapFont font, String s) {
            int w = 0;
            for (char ch : s.toCharArray()) {
                MapFont.CharacterSprite sp = font.getChar(ch);
                if (sp != null) w += sp.getWidth() + 1;
            }
            return Math.max(0, w - 1);
        }

        private static void drawText(MapCanvas canvas, MapFont font, String s, int x, int y, int scale, Color color) {
            int cx = x;
            for (char ch : s.toCharArray()) {
                MapFont.CharacterSprite sp = font.getChar(ch);
                if (sp == null) continue;
                for (int r = 0; r < sp.getHeight(); r++) {
                    for (int c = 0; c < sp.getWidth(); c++) {
                        if (!sp.get(r, c)) continue;
                        for (int dx = 0; dx < scale; dx++) {
                            for (int dy = 0; dy < scale; dy++) {
                                int px = cx + c * scale + dx;
                                int py = y + r * scale + dy;
                                if (px >= 0 && px < 128 && py >= 0 && py < 128) canvas.setPixelColor(px, py, color);
                            }
                        }
                    }
                }
                cx += (sp.getWidth() + 1) * scale;
            }
        }
    }

    private ItemStack makeMap() {
        ItemStack it = new ItemStack(Material.FILLED_MAP);
        MapMeta meta = (MapMeta) it.getItemMeta();
        meta.setMapView(mapView);
        meta.displayName(Component.text("Przepisz tekst z mapy na czat", NamedTextColor.GOLD));
        meta.getPersistentDataContainer().set(mapKey, PersistentDataType.BYTE, (byte) 1);
        it.setItemMeta(meta);
        return it;
    }

    private boolean isMap(ItemStack it) {
        if (it == null || it.getType() != Material.FILLED_MAP || !it.hasItemMeta()) return false;
        return it.getItemMeta().getPersistentDataContainer().has(mapKey, PersistentDataType.BYTE);
    }

    private static boolean isEmpty(ItemStack it) {
        return it == null || it.getType().isAir();
    }

    // ================= sesja =================

    private void startSession(Player p) {
        if (p.hasPermission("antybot.bypass") || verified.contains(p.getUniqueId())) return;

        restoreLeftovers(p);

        Session s = new Session();
        PlayerInventory inv = p.getInventory();
        s.origHeld = inv.getHeldItemSlot();
        ItemStack map = makeMap();

        // 1) wolny slot na hotbarze: mapa tam, przedmioty gracza zostaja nietkniete
        int free = -1;
        for (int i = 0; i < 9; i++) {
            if (isEmpty(inv.getItem(i))) { free = i; break; }
        }
        if (free != -1) {
            inv.setItem(free, map);
            inv.setHeldItemSlot(free);
            s.mapSlot = free;
        } else {
            // 2) hotbar pelny: mapa idzie do off-handa, jego zawartosc jest zapamietana i oddana po weryfikacji
            ItemStack off = inv.getItemInOffHand();
            if (!isEmpty(off)) {
                s.offBackup = off.clone();
                writeBackup(p, off);
            }
            inv.setItemInOffHand(map);
            s.mapSlot = -1;
        }

        sessions.put(p.getUniqueId(), s);
        p.setInvulnerable(true);

        int timeout = getConfig().getInt("timeout-seconds", 30);
        s.timeout = Bukkit.getScheduler().runTaskLater(this, () -> {
            if (sessions.containsKey(p.getUniqueId())) fail(p, "Nie przeszedles weryfikacji w czasie.");
        }, timeout * 20L);

        p.sendMessage(Component.text("[AntiBot] ", NamedTextColor.GOLD)
                .append(Component.text("Przepisz na czacie tekst z mapy w rece. Masz " + timeout + " s.", NamedTextColor.YELLOW)));
        p.sendActionBar(Component.text("Przepisz tekst z mapy na czat", NamedTextColor.AQUA));
    }

    /** Oddaje graczowi jego rzeczy i usuwa mape. */
    private void cleanup(Player p, Session s) {
        PlayerInventory inv = p.getInventory();
        if (s.mapSlot >= 0) {
            if (isMap(inv.getItem(s.mapSlot))) inv.setItem(s.mapSlot, null);
            inv.setHeldItemSlot(s.origHeld);
        } else {
            inv.setItemInOffHand(s.offBackup); // null = pusta reka
            deleteBackup(p);
        }
        removeStrayMaps(p);
        p.setInvulnerable(false);
    }

    private void removeStrayMaps(Player p) {
        PlayerInventory inv = p.getInventory();
        for (int i = 0; i < inv.getSize(); i++) {
            if (isMap(inv.getItem(i))) inv.setItem(i, null);
        }
    }

    private void pass(Player p) {
        Session s = sessions.remove(p.getUniqueId());
        if (s == null) return;
        if (s.timeout != null) s.timeout.cancel();
        cleanup(p, s);
        if (getConfig().getBoolean("remember-verified", true)) {
            verified.add(p.getUniqueId());
            saveVerified();
        }
        p.sendMessage(Component.text("[AntiBot] ", NamedTextColor.GOLD)
                .append(Component.text("Jestes czlowiekiem. Milej gry!", NamedTextColor.GREEN)));
    }

    private void fail(Player p, String reason) {
        Session s = sessions.remove(p.getUniqueId());
        if (s == null) return;
        if (s.timeout != null) s.timeout.cancel();
        cleanup(p, s);
        p.kick(Component.text("AntiBot: " + reason, NamedTextColor.RED));
    }

    // ================= backup off-handa (na wypadek crasha) =================

    private File backupFile(Player p) {
        return new File(backupDir, p.getUniqueId() + ".yml");
    }

    private void writeBackup(Player p, ItemStack item) {
        YamlConfiguration y = new YamlConfiguration();
        y.set("item", item);
        try { y.save(backupFile(p)); }
        catch (IOException e) { getLogger().warning("Nie zapisano backupu: " + e.getMessage()); }
    }

    private void deleteBackup(Player p) {
        File f = backupFile(p);
        if (f.exists()) f.delete();
    }

    /** Po crashu/restarcie w trakcie weryfikacji: oddaj przedmiot z off-handa i wywal stare mapy. */
    private void restoreLeftovers(Player p) {
        File f = backupFile(p);
        PlayerInventory inv = p.getInventory();
        if (f.exists()) {
            ItemStack it = YamlConfiguration.loadConfiguration(f).getItemStack("item");
            if (isMap(inv.getItemInOffHand())) inv.setItemInOffHand(null);
            if (it != null) {
                if (isEmpty(inv.getItemInOffHand())) {
                    inv.setItemInOffHand(it);
                } else {
                    inv.addItem(it).values().forEach(r -> p.getWorld().dropItemNaturally(p.getLocation(), r));
                }
            }
            f.delete();
        }
        removeStrayMaps(p);
    }

    private void saveVerified() {
        YamlConfiguration yml = new YamlConfiguration();
        yml.set("verified", verified.stream().map(UUID::toString).toList());
        try { yml.save(verifiedFile); }
        catch (IOException e) { getLogger().warning("Nie zapisano verified.yml: " + e.getMessage()); }
    }

    // ================= eventy =================

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        restoreLeftovers(p);
        startSession(p);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        Player p = e.getPlayer();
        Session s = sessions.remove(p.getUniqueId());
        if (s == null) return;
        if (s.timeout != null) s.timeout.cancel();
        cleanup(p, s);
    }

    private static String norm(String s) {
        return s.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncChatEvent e) {
        Player p = e.getPlayer();
        if (!sessions.containsKey(p.getUniqueId())) return;
        e.setCancelled(true);
        String txt = PlainTextComponentSerializer.plainText().serialize(e.message());
        Bukkit.getScheduler().runTask(this, () -> check(p, txt));
    }

    private void check(Player p, String txt) {
        Session s = sessions.get(p.getUniqueId());
        if (s == null) return;
        if (norm(txt).equals(norm(phrase))) {
            pass(p);
            return;
        }
        s.failures++;
        int max = getConfig().getInt("max-failures", 3);
        if (s.failures >= max) {
            fail(p, "Za duzo blednych odpowiedzi.");
        } else {
            p.sendMessage(Component.text("Zle! Przepisz dokladnie tekst z mapy. (" + s.failures + "/" + max + ")", NamedTextColor.RED));
        }
    }

    // ---------- blokady dla niezweryfikowanych ----------

    private boolean locked(Player p) { return sessions.containsKey(p.getUniqueId()); }

    @EventHandler
    public void onMove(PlayerMoveEvent e) {
        if (!locked(e.getPlayer())) return;
        if (e.hasChangedPosition()) {
            Location from = e.getFrom();
            Location to = e.getTo();
            e.setTo(new Location(from.getWorld(), from.getX(), from.getY(), from.getZ(), to.getYaw(), to.getPitch()));
        }
    }

    @EventHandler public void onCmd(PlayerCommandPreprocessEvent e) { if (locked(e.getPlayer())) e.setCancelled(true); }
    @EventHandler public void onInteract(PlayerInteractEvent e) { if (locked(e.getPlayer())) e.setCancelled(true); }
    @EventHandler public void onInteractEntity(PlayerInteractEntityEvent e) { if (locked(e.getPlayer())) e.setCancelled(true); }
    @EventHandler public void onDrop(PlayerDropItemEvent e) { if (locked(e.getPlayer())) e.setCancelled(true); }
    @EventHandler public void onBreak(BlockBreakEvent e) { if (locked(e.getPlayer())) e.setCancelled(true); }
    @EventHandler public void onPlace(BlockPlaceEvent e) { if (locked(e.getPlayer())) e.setCancelled(true); }
    @EventHandler public void onSwap(PlayerSwapHandItemsEvent e) { if (locked(e.getPlayer())) e.setCancelled(true); }
    @EventHandler public void onHeld(PlayerItemHeldEvent e) { if (locked(e.getPlayer())) e.setCancelled(true); }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (e.getWhoClicked() instanceof Player p && locked(p)) e.setCancelled(true);
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getWhoClicked() instanceof Player p && locked(p)) e.setCancelled(true);
    }

    @EventHandler
    public void onPickup(EntityPickupItemEvent e) {
        if (e.getEntity() instanceof Player p && locked(p)) e.setCancelled(true);
    }

    @EventHandler
    public void onDamage(EntityDamageEvent e) {
        if (e.getEntity() instanceof Player p && locked(p)) e.setCancelled(true);
    }
}
