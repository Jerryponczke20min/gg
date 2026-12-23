package pl.sklep;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.*;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.regex.*;

public final class SklepPlugin extends JavaPlugin implements Listener {
    static final class Menu implements InventoryHolder {
        final Map<Integer, Consumer<ClickType>> actions = new HashMap<>();
        Consumer<ItemStack> ownInventory;
        Inventory inv;
        @Override public Inventory getInventory() { return inv; }
        void set(int slot, ItemStack item, Consumer<ClickType> action) {
            inv.setItem(slot, item);
            if (action != null) actions.put(slot, action);
        }
    }

    record Entry(String id, ItemStack item, double price) {}

    private Economy eco;
    private File file;
    private final YamlConfiguration data = new YamlConfiguration();
    private final Map<UUID, Consumer<String>> prompts = new ConcurrentHashMap<>();

    @Override public void onEnable() {
        saveDefaultConfig();
        var rsp = getServer().getServicesManager().getRegistration(Economy.class);
        file = new File(getDataFolder(), "data.yml");
        try {
            if (rsp == null) throw new IllegalStateException("brak pluginu ekonomii");
            if (file.exists()) data.load(file);
        } catch (Exception e) {
            getLogger().severe("Nie można uruchomić sklepu: " + e);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        eco = rsp.getProvider();
        getServer().getPluginManager().registerEvents(this, this);
    }

    @Override public void onDisable() {
        for (Player p : getServer().getOnlinePlayers())
            if (p.getOpenInventory().getTopInventory().getHolder() instanceof Menu) p.closeInventory();
    }

    @Override public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player p)) return true;
        if (args.length == 0) { main(p); return true; }
        if (!p.hasPermission("sklep.admin")) { msg(p, "&cBrak uprawnień."); return true; }
        if (args.length >= 2 && args[0].equalsIgnoreCase("dodaj")) {
            String type = args[1].toLowerCase(Locale.ROOT);
            boolean sell = args.length > 2 && args[2].toLowerCase(Locale.ROOT).startsWith("sprzed");
            if (type.equals("czas")) { editor(p, true, sell, 0); return true; }
            if (type.equals("kasa") || type.equals("forsa")) { editor(p, false, sell, 0); return true; }
        }
        msg(p, "Użycie: &e/sklep dodaj <kasa|czas> [sprzedaz]");
        return true;
    }

    // ---------- dane ----------

    private static String path(boolean time, boolean sell) {
        return (time ? "czas." : "kasa.") + (sell ? "sprzedaz" : "kupno");
    }

    private Entry entry(String path, String id) {
        var s = data.getConfigurationSection(path + "." + id);
        if (s == null) return null;
        ItemStack item = s.getItemStack("item");
        return item == null ? null : new Entry(id, item, s.getDouble("price"));
    }

    private List<Entry> entries(String path) {
        var s = data.getConfigurationSection(path);
        if (s == null) return new ArrayList<>();
        return new ArrayList<>(s.getKeys(false).stream().map(id -> entry(path, id)).filter(Objects::nonNull).toList());
    }

    private void save() {
        try { data.save(file); }
        catch (IOException e) { getLogger().severe("Błąd zapisu: " + e); }
    }

    // ---------- wygląd ----------

    private static Component text(String s) {
        return LegacyComponentSerializer.legacyAmpersand().deserialize(s)
                .decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }

    private void msg(Player p, String s) { p.sendMessage(text("&8[&aSklep&8] &7" + s)); }

    private static ItemStack icon(Material m, String name, String... lore) {
        ItemStack it = new ItemStack(m);
        ItemMeta meta = it.getItemMeta();
        meta.displayName(text(name));
        meta.lore(Arrays.stream(lore).map(SklepPlugin::text).toList());
        it.setItemMeta(meta);
        return it;
    }

    private static ItemStack withLore(ItemStack base, String... lines) {
        ItemStack it = base.clone();
        ItemMeta meta = it.getItemMeta();
        List<Component> lore = meta.hasLore() ? new ArrayList<>(meta.lore()) : new ArrayList<>();
        for (String line : lines) lore.add(text(line));
        meta.lore(lore);
        it.setItemMeta(meta);
        return it;
    }

    private static int width(String s) {
        int w = 0;
        for (char c : s.toCharArray())
            w += switch (c) {
                case 'i', '.', ':', '!' -> 2;
                case 'l' -> 3;
                case ' ', 't', 'I', '(', ')' -> 4;
                case 'f', 'k' -> 5;
                default -> 6;
            };
        return w;
    }

    private Menu menu(Player p, int rows, String title) {
        Menu m = new Menu();
        int shift = Math.max(0, (176 - width(title)) / 2 - 8);
        Component full = text(" ".repeat(shift / 4) + title);
        if (getConfig().getBoolean("tekstury")) {
            // kolor wybrany w /ustawienia rynku
            int color = Math.floorMod(p.getPersistentDataContainer()
                    .getOrDefault(new NamespacedKey("rynek", "kolor"), PersistentDataType.INTEGER, 0), 6);
            char glyph = (char) ((rows == 6 ? 0xE000 : 0xE010) + color);
            Key font = Key.key("rynek", "gui");
            full = Component.text()
                    .append(Component.text("\uF001" + glyph + "\uF002", NamedTextColor.WHITE).font(font))
                    .append(Component.text(String.valueOf((char) (0xF100 + shift))).font(font))
                    .append(text("&f" + title).font(Key.key("minecraft", "default")))
                    .build();
        }
        m.inv = Bukkit.createInventory(m, rows * 9, full);
        return m;
    }

    // ---------- czas i pieniądze ----------

    private static String format(boolean time, double v) {
        if (!time) return String.format(Locale.US, "%,.2f$", v);
        long s = (long) v / 20;
        String out = (s >= 86400 ? s / 86400 + "d " : "") + (s >= 3600 ? s / 3600 % 24 + "h " : "")
                + (s >= 60 ? s / 60 % 60 + "m " : "") + (s % 60 > 0 || s == 0 ? s % 60 + "s" : "");
        return out.trim();
    }

    /** kasa: 8, 5k, 1.5m; czas: 30s, 10m, 2h, 1d (sama liczba = minuty), wynik w tickach */
    private static double parse(boolean time, String raw) {
        Matcher m = Pattern.compile(time ? "(\\d{1,7})([smhd]?)" : "(\\d{1,12}(?:\\.\\d{1,2})?)([km]?)")
                .matcher(raw.trim().toLowerCase(Locale.ROOT).replace(',', '.'));
        if (!m.matches()) return -1;
        double v = Double.parseDouble(m.group(1));
        if (time) {
            v *= 20 * switch (m.group(2)) { case "s" -> 1; case "h" -> 3600; case "d" -> 86400; default -> 60; };
            return v > 0 && v <= Integer.MAX_VALUE ? v : -1;
        }
        if (m.group(2).equals("k")) v *= 1_000;
        if (m.group(2).equals("m")) v *= 1_000_000;
        return v > 0 ? v : -1;
    }

    private boolean take(Player p, boolean time, double v) {
        if (!time) return eco.has(p, v) && eco.withdrawPlayer(p, v).transactionSuccess();
        int have = p.getStatistic(Statistic.PLAY_ONE_MINUTE); // mimo nazwy liczone w tickach
        if (have < v) return false;
        p.setStatistic(Statistic.PLAY_ONE_MINUTE, have - (int) v);
        return true;
    }

    private boolean give(Player p, boolean time, double v) {
        if (!time) return eco.depositPlayer(p, v).transactionSuccess();
        long sum = p.getStatistic(Statistic.PLAY_ONE_MINUTE) + (long) v;
        p.setStatistic(Statistic.PLAY_ONE_MINUTE, (int) Math.min(Integer.MAX_VALUE, sum));
        return true;
    }

    // ---------- sklep ----------

    private void main(Player p) {
        Menu m = menu(p, 3, "Sklep");
        m.set(11, icon(Material.GOLD_INGOT, "&6Sklep za kasę"), c -> shop(p, false, false, 0));
        m.set(15, icon(Material.CLOCK, "&bSklep za czas"), c -> shop(p, true, false, 0));
        p.openInventory(m.inv);
    }

    private void shop(Player p, boolean time, boolean sell, int page) {
        List<Entry> list = entries(path(time, sell)).stream().filter(e -> e.price() > 0).toList();
        int pages = Math.max(1, (list.size() + 44) / 45);
        int current = Math.max(0, Math.min(page, pages - 1));
        Menu m = menu(p, 6, (sell ? "Sprzedaż za " : "Kupno za ") + (time ? "czas" : "kasę"));
        for (int i = 0; i < 45 && current * 45 + i < list.size(); i++) {
            Entry e = list.get(current * 45 + i);
            if (sell) m.set(i, withLore(e.item(), "", "&8» &7Dostajesz za sztukę: &a" + format(time, e.price()), "",
                    "&aKliknij lewy przycisk, aby sprzedać pojedynczo",
                    "&eShift + lewy, aby sprzedać wszystkie"), c -> {
                if (c.isLeftClick()) sell(p, time, e.id(), c.isShiftClick());
            });
            else m.set(i, withLore(e.item(), "", "&8» &7Cena: &a" + format(time, e.price()), "",
                    "&aKliknij, aby kupić!"), c -> confirm(p, time, e, current));
        }
        if (current > 0) m.set(45, icon(Material.GRAY_DYE, "&aPoprzednia strona"), c -> shop(p, time, sell, current - 1));
        if (current + 1 < pages) m.set(53, icon(Material.LIME_DYE, "&aNastępna strona"), c -> shop(p, time, sell, current + 1));
        m.set(48, icon(Material.ARROW, "&cPowrót"), c -> main(p));
        m.set(49, icon(Material.BARRIER, "&cZamknij!"), c -> p.closeInventory());
        m.set(50, icon(sell ? Material.EMERALD : Material.HOPPER, sell ? "&aPrzejdź do kupna" : "&ePrzejdź do sprzedaży"),
                c -> shop(p, time, !sell, 0));
        p.openInventory(m.inv);
    }

    private void confirm(Player p, boolean time, Entry e, int page) {
        Menu m = menu(p, 3, "Potwierdź zakup");
        m.set(11, icon(Material.RED_DYE, "&cAnuluj zakup"), c -> shop(p, time, false, page));
        m.set(13, withLore(e.item(), "", "&8» &7Cena: &a" + format(time, e.price())), null);
        m.set(15, icon(Material.LIME_DYE, "&aPotwierdzam zakup"), c -> {
            buy(p, time, e);
            shop(p, time, false, page);
        });
        p.openInventory(m.inv);
    }

    private void buy(Player p, boolean time, Entry shown) {
        Entry e = entry(path(time, false), shown.id());
        if (e == null || e.price() != shown.price()) { msg(p, "&cOferta się zmieniła."); return; }
        Inventory copy = Bukkit.createInventory(null, 36);
        ItemStack[] content = p.getInventory().getStorageContents();
        for (int i = 0; i < content.length; i++)
            if (content[i] != null) copy.setItem(i, content[i].clone());
        if (!copy.addItem(e.item().clone()).isEmpty()) { msg(p, "&cBrak miejsca w ekwipunku."); return; }
        if (!take(p, time, e.price())) { msg(p, time ? "&cMasz za mało czasu." : "&cMasz za mało pieniędzy."); return; }
        p.getInventory().addItem(e.item().clone());
        msg(p, "Kupiono za &a" + format(time, e.price()));
    }

    private void sell(Player p, boolean time, String id, boolean all) {
        Entry e = entry(path(time, true), id);
        if (e == null || e.price() <= 0) return;
        ItemStack[] content = p.getInventory().getStorageContents();
        int count = 0;
        for (ItemStack it : content)
            if (it != null && it.isSimilar(e.item())) count += it.getAmount();
        if (count == 0) { msg(p, "&cNie masz tego przedmiotu."); return; }
        int sold = all ? count : 1;
        double earned = e.price() * sold;
        if (!give(p, time, earned)) { msg(p, "&cBłąd płatności."); return; }
        int left = sold;
        for (int i = 0; i < content.length && left > 0; i++) {
            if (content[i] == null || !content[i].isSimilar(e.item())) continue;
            int n = Math.min(left, content[i].getAmount());
            content[i].setAmount(content[i].getAmount() - n);
            left -= n;
        }
        p.getInventory().setStorageContents(content);
        msg(p, "Sprzedano &f" + sold + " szt. &7za &a" + format(time, earned));
    }

    // ---------- edytor admina ----------

    private void editor(Player p, boolean time, boolean sell, int page) {
        String path = path(time, sell);
        List<Entry> list = entries(path);
        int pages = list.size() / 45 + 1;
        int current = Math.max(0, Math.min(page, pages - 1));
        Menu m = menu(p, 6, "Edytor: " + (sell ? "sprzedaż" : "kupno"));
        for (int i = 0; i < 45 && current * 45 + i < list.size(); i++) {
            Entry e = list.get(current * 45 + i);
            m.set(i, withLore(e.item(), "",
                    "&8» &7Cena: " + (e.price() > 0 ? "&a" + format(time, e.price()) : "&cbrak (niewidoczny)"),
                    "&eShift + klik: ustaw cenę", "&cQ: usuń"), c -> {
                if (c == ClickType.DROP) {
                    data.set(path + "." + e.id(), null);
                    save();
                    editor(p, time, sell, current);
                } else if (c.isShiftClick()) ask(p, time, sell, current, e.id());
            });
        }
        // klik w przedmiot w swoim ekwipunku dodaje jego kopię
        m.ownInventory = item -> {
            String key = path + "." + UUID.randomUUID();
            data.set(key + ".item", sell ? item.asOne() : item.clone());
            data.set(key + ".price", 0);
            save();
            editor(p, time, sell, list.size() / 45);
        };
        if (current > 0) m.set(45, icon(Material.GRAY_DYE, "&aPoprzednia strona"), c -> editor(p, time, sell, current - 1));
        if (current + 1 < pages) m.set(53, icon(Material.LIME_DYE, "&aNastępna strona"), c -> editor(p, time, sell, current + 1));
        m.set(49, icon(Material.BOOK, "&aJak dodać przedmiot?",
                "&7Kliknij przedmiot w swoim ekwipunku.", "&7Potem Shift + klik tutaj i wpisz cenę."), null);
        m.set(50, icon(Material.COMPARATOR, sell ? "&ePrzełącz na kupno" : "&ePrzełącz na sprzedaż"),
                c -> editor(p, time, !sell, 0));
        p.openInventory(m.inv);
    }

    private void ask(Player p, boolean time, boolean sell, int page, String id) {
        p.closeInventory();
        msg(p, "Napisz cenę na czacie (" + (time ? "np. 30s, 10m, 2h" : "np. 8, 5k") + ") lub &eanuluj&7.");
        prompts.put(p.getUniqueId(), input -> {
            if (!input.equalsIgnoreCase("anuluj")) {
                double price = parse(time, input);
                if (price < 0) { msg(p, "&cZła cena."); ask(p, time, sell, page, id); return; }
                String key = path(time, sell) + "." + id;
                if (data.contains(key)) { data.set(key + ".price", price); save(); }
            }
            editor(p, time, sell, page);
        });
    }

    // ---------- zdarzenia ----------

    @EventHandler public void click(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof Menu menu)) return;
        e.setCancelled(true);
        ClickType click = e.getClick();
        if (!(click.isLeftClick() || click.isRightClick() || click == ClickType.DROP)) return;
        Runnable run = null;
        var action = menu.actions.get(e.getRawSlot());
        if (action != null) run = () -> action.accept(click);
        else if (menu.ownInventory != null && e.getClickedInventory() == e.getView().getBottomInventory()
                && e.getCurrentItem() != null && !e.getCurrentItem().getType().isAir()) {
            ItemStack item = e.getCurrentItem().clone();
            run = () -> menu.ownInventory.accept(item);
        }
        if (run == null) return;
        Runnable task = run;
        getServer().getScheduler().runTask(this, () -> {
            if (e.getWhoClicked().getOpenInventory().getTopInventory().getHolder() == menu) task.run();
        });
    }

    @EventHandler public void drag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof Menu) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST) public void chat(AsyncChatEvent e) {
        Consumer<String> prompt = prompts.remove(e.getPlayer().getUniqueId());
        if (prompt == null) return;
        e.setCancelled(true);
        String input = PlainTextComponentSerializer.plainText().serialize(e.message()).trim();
        getServer().getScheduler().runTask(this, () -> prompt.accept(input));
    }

    @EventHandler public void quit(PlayerQuitEvent e) { prompts.remove(e.getPlayer().getUniqueId()); }
}
