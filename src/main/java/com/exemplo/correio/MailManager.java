package com.exemplo.correio;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitTask;

import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;

public class MailManager {

    private final CorreioPlugin plugin;
    private final File file;
    private FileConfiguration dataConfig;
    private final Map<UUID, List<Letter>> letters = new HashMap<>();
    private final Set<UUID> ignoredPlayers = new HashSet<>();
    private final Set<UUID> mutedPlayers = new HashSet<>();

    // ── Otimização: save assíncrono com debounce ──
    private boolean dirty = false;
    private BukkitTask saveTask = null;

    // ── Otimização: log assíncrono com fila ──
    private final ConcurrentLinkedQueue<String> logQueue = new ConcurrentLinkedQueue<>();
    private BukkitTask logTask = null;

    // ── Cache de config para evitar leituras repetidas ──
    private Material sendMaterial = Material.BOOK;
    private Material unreadMaterial = Material.BOOK;
    private Material readMaterial = Material.MAP;
    private int cooldownSeconds = 10;
    private int maxMessageLength = 256;
    private int maxMailboxSize = 100;
    private int autoSaveDelay = 5;
    private boolean logEnabled = true;

    public MailManager(CorreioPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "data.yml");
        loadConfigCache();
        loadData();
        startLogFlusher();
    }

    /** Carrega valores da config e mantém em cache (sem acessar disco a cada uso) */
    public void loadConfigCache() {
        FileConfiguration cfg = plugin.getConfig();
        sendMaterial = parseMaterial(cfg.getString("settings.letter-send-material", "BOOK"), Material.BOOK);
        unreadMaterial = parseMaterial(cfg.getString("settings.letter-unread-material", "BOOK"), Material.BOOK);
        readMaterial = parseMaterial(cfg.getString("settings.letter-read-material", "MAP"), Material.MAP);
        cooldownSeconds = cfg.getInt("settings.cooldown", 10);
        maxMessageLength = cfg.getInt("settings.max-message-length", 256);
        maxMailboxSize = cfg.getInt("settings.max-mailbox-size", 100);
        autoSaveDelay = cfg.getInt("settings.auto-save-delay", 5);
        logEnabled = cfg.getBoolean("settings.log-enabled", true);
    }

    // ══════════════════════════════════════
    //          Getters de config cache
    // ══════════════════════════════════════

    public Material getSendMaterial() { return sendMaterial; }
    public Material getUnreadMaterial() { return unreadMaterial; }
    public Material getReadMaterial() { return readMaterial; }
    public int getCooldownSeconds() { return cooldownSeconds; }
    public int getMaxMessageLength() { return maxMessageLength; }
    public int getMaxMailboxSize() { return maxMailboxSize; }

    // ══════════════════════════════════════
    //          Operações de cartas
    // ══════════════════════════════════════

    public void sendLetter(Player sender, UUID receiverUUID, String message) {
        List<Letter> receiverMailbox = letters.computeIfAbsent(receiverUUID, k -> new ArrayList<>());

        Letter letter = new Letter(
            UUID.randomUUID(),
            sender.getUniqueId(),
            sender.getName(),
            message,
            System.currentTimeMillis(),
            false
        );

        receiverMailbox.add(0, letter);
        scheduleSave();

        String receiverName = Bukkit.getOfflinePlayer(receiverUUID).getName();
        log("ENVIADA", "ID: " + letter.getId()
            + " | De: " + sender.getName()
            + " -> Para: " + (receiverName != null ? receiverName : receiverUUID)
            + " | Msg: " + message);

        // Notificação em tempo real
        Player target = Bukkit.getPlayer(receiverUUID);
        if (target != null && target.isOnline() && !isMuted(receiverUUID)) {
            target.sendMessage(msg("received").replace("{sender}", sender.getName()));
            target.playSound(target.getLocation(), org.bukkit.Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1f, 1f);
        }
    }

    public List<Letter> getLetters(UUID playerUUID) {
        return letters.getOrDefault(playerUUID, Collections.emptyList());
    }

    public int getUnreadCount(UUID playerUUID) {
        List<Letter> list = letters.get(playerUUID);
        if (list == null) return 0;
        int count = 0;
        for (Letter l : list) { if (!l.isRead()) count++; }
        return count;
    }

    public void markAsRead(UUID playerUUID, Letter letter) {
        letter.setRead(true);
        scheduleSave();
        log("LIDA", "ID: " + letter.getId() + " | Leitor: " + Bukkit.getOfflinePlayer(playerUUID).getName());
    }

    public void deleteLetter(UUID playerUUID, UUID letterId) {
        List<Letter> playerLetters = letters.get(playerUUID);
        if (playerLetters != null) {
            boolean removed = playerLetters.removeIf(l -> l.getId().equals(letterId));
            if (removed) {
                scheduleSave();
                log("APAGADA", "ID: " + letterId + " | Por: " + Bukkit.getOfflinePlayer(playerUUID).getName());
            }
        }
    }

    public int deleteAllRead(UUID playerUUID) {
        List<Letter> playerLetters = letters.get(playerUUID);
        if (playerLetters == null) return 0;

        int count = 0;
        Iterator<Letter> it = playerLetters.iterator();
        while (it.hasNext()) {
            if (it.next().isRead()) { it.remove(); count++; }
        }
        if (count > 0) {
            scheduleSave();
            log("LIMPEZA", count + " carta(s) lida(s) apagadas | Por: " + Bukkit.getOfflinePlayer(playerUUID).getName());
        }
        return count;
    }

    public int deleteAll(UUID playerUUID) {
        List<Letter> playerLetters = letters.get(playerUUID);
        if (playerLetters == null) return 0;

        int count = playerLetters.size();
        if (count > 0) {
            playerLetters.clear();
            scheduleSave();
            log("LIMPEZA_TOTAL", count + " carta(s) apagadas | Por: " + Bukkit.getOfflinePlayer(playerUUID).getName());
        }
        return count;
    }

    // ══════════════════════════════════════
    //       Silenciar / Mutar
    // ══════════════════════════════════════

    public boolean toggleIgnored(UUID playerUUID) {
        boolean added;
        if (ignoredPlayers.contains(playerUUID)) {
            ignoredPlayers.remove(playerUUID);
            added = false;
        } else {
            ignoredPlayers.add(playerUUID);
            added = true;
        }
        scheduleSave();
        return added;
    }

    public boolean isIgnored(UUID playerUUID) { return ignoredPlayers.contains(playerUUID); }

    public boolean toggleMuted(UUID playerUUID) {
        boolean added;
        if (mutedPlayers.contains(playerUUID)) {
            mutedPlayers.remove(playerUUID);
            added = false;
        } else {
            mutedPlayers.add(playerUUID);
            added = true;
        }
        scheduleSave();
        return added;
    }

    public boolean isMuted(UUID playerUUID) { return mutedPlayers.contains(playerUUID); }

    // ══════════════════════════════════════
    //    Persistência (async com debounce)
    // ══════════════════════════════════════

    /** Marca como sujo e agenda um save assíncrono após o delay configurado */
    private void scheduleSave() {
        dirty = true;
        if (saveTask != null) return; // já tem um save agendado

        saveTask = Bukkit.getScheduler().runTaskLaterAsynchronously(plugin, () -> {
            saveTask = null;
            if (dirty) {
                dirty = false;
                saveDataSync();
            }
        }, autoSaveDelay * 20L); // converte segundos para ticks
    }

    /** Save síncrono - chamado apenas na thread async ou no shutdown */
    private synchronized void saveDataSync() {
        YamlConfiguration cfg = new YamlConfiguration();

        List<String> ignoredList = new ArrayList<>(ignoredPlayers.size());
        for (UUID uuid : ignoredPlayers) ignoredList.add(uuid.toString());
        cfg.set("ignored", ignoredList);

        List<String> mutedList = new ArrayList<>(mutedPlayers.size());
        for (UUID uuid : mutedPlayers) mutedList.add(uuid.toString());
        cfg.set("muted", mutedList);

        for (var entry : letters.entrySet()) {
            String uuidStr = entry.getKey().toString();
            for (Letter letter : entry.getValue()) {
                String path = "mailboxes." + uuidStr + "." + letter.getId().toString();
                if (letter.getSenderUUID() != null) {
                    cfg.set(path + ".senderUUID", letter.getSenderUUID().toString());
                }
                cfg.set(path + ".sender", letter.getSenderName());
                cfg.set(path + ".content", letter.getContent());
                cfg.set(path + ".date", letter.getTimestamp());
                cfg.set(path + ".read", letter.isRead());
            }
        }

        try {
            cfg.save(file);
        } catch (IOException e) {
            plugin.getLogger().severe("Não foi possível salvar os dados do correio!");
            e.printStackTrace();
        }
    }

    /** Salva no desligamento (bloqueante, garante que dados não se perdem) */
    public void shutdown() {
        // Cancela tasks pendentes
        if (saveTask != null) { saveTask.cancel(); saveTask = null; }
        if (logTask != null) { logTask.cancel(); logTask = null; }

        // Força save e flush de logs
        saveDataSync();
        flushLogs();
    }

    /** Alias público para saves manuais (ex: comando admin) */
    public void saveData() {
        scheduleSave();
    }

    private void loadData() {
        if (!file.exists()) return;
        dataConfig = YamlConfiguration.loadConfiguration(file);

        if (dataConfig.contains("ignored")) {
            for (String uuidStr : dataConfig.getStringList("ignored")) {
                try { ignoredPlayers.add(UUID.fromString(uuidStr)); }
                catch (IllegalArgumentException ignored) {}
            }
        }

        if (dataConfig.contains("muted")) {
            for (String uuidStr : dataConfig.getStringList("muted")) {
                try { mutedPlayers.add(UUID.fromString(uuidStr)); }
                catch (IllegalArgumentException ignored) {}
            }
        }

        ConfigurationSection mailboxes = dataConfig.getConfigurationSection("mailboxes");
        if (mailboxes != null) {
            for (String uuidStr : mailboxes.getKeys(false)) {
                try {
                    UUID uuid = UUID.fromString(uuidStr);
                    List<Letter> playerLetters = new ArrayList<>();

                    ConfigurationSection section = mailboxes.getConfigurationSection(uuidStr);
                    if (section != null) {
                        for (String letterId : section.getKeys(false)) {
                            try {
                                String path = uuidStr + "." + letterId;
                                String senderUUIDStr = mailboxes.getString(path + ".senderUUID");
                                UUID senderUUID = senderUUIDStr != null ? UUID.fromString(senderUUIDStr) : null;

                                playerLetters.add(new Letter(
                                    UUID.fromString(letterId),
                                    senderUUID,
                                    mailboxes.getString(path + ".sender"),
                                    mailboxes.getString(path + ".content"),
                                    mailboxes.getLong(path + ".date"),
                                    mailboxes.getBoolean(path + ".read")
                                ));
                            } catch (IllegalArgumentException ignored) {}
                        }
                    }
                    playerLetters.sort((a, b) -> Long.compare(b.getTimestamp(), a.getTimestamp()));
                    letters.put(uuid, playerLetters);
                } catch (IllegalArgumentException ignored) {}
            }
        }
    }

    // ══════════════════════════════════════
    //     Logging assíncrono com fila
    // ══════════════════════════════════════

    public void log(String type, String info) {
        if (!logEnabled) return;
        SimpleDateFormat sdf = new SimpleDateFormat("dd/MM/yyyy HH:mm:ss");
        String line = "[" + sdf.format(new Date()) + "] [" + type + "] " + info;
        logQueue.add(line);
    }

    /** Inicia task que faz flush dos logs a cada 10 segundos async */
    private void startLogFlusher() {
        if (!logEnabled) return;
        logTask = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::flushLogs, 200L, 200L);
    }

    /** Escreve todos os logs pendentes em disco de uma vez */
    private void flushLogs() {
        if (logQueue.isEmpty()) return;

        SimpleDateFormat fileFormat = new SimpleDateFormat("yyyy-MM-dd");
        File dailyLogFile = new File(plugin.getDataFolder(), "logs-" + fileFormat.format(new Date()) + ".txt");

        try (FileWriter fw = new FileWriter(dailyLogFile, true);
             PrintWriter pw = new PrintWriter(fw)) {
            String line;
            while ((line = logQueue.poll()) != null) {
                pw.println(line);
            }
        } catch (IOException e) {
            plugin.getLogger().warning("Erro ao salvar log: " + e.getMessage());
        }
    }

    // ══════════════════════════════════════
    //          Utilitários
    // ══════════════════════════════════════

    /** Lê mensagem da config com prefixo e traduz cores */
    public String msg(String key) {
        String prefix = plugin.getConfig().getString("messages.prefix", "&e[Correio] ");
        String message = plugin.getConfig().getString("messages." + key, "");
        return (prefix + message).replace("&", "§");
    }

    /** Lê mensagem da config SEM prefixo e traduz cores */
    public String rawMsg(String key) {
        return plugin.getConfig().getString("messages." + key, "").replace("&", "§");
    }

    private Material parseMaterial(String name, Material fallback) {
        try {
            return Material.valueOf(name.toUpperCase());
        } catch (IllegalArgumentException e) {
            plugin.getLogger().warning("Material inválido na config: '" + name + "'. Usando " + fallback.name());
            return fallback;
        }
    }

    // ══════════════════════════════════════
    //          GUI - Caixa de Correio
    // ══════════════════════════════════════

    public void openMailbox(Player player, int page) {
        openMailbox(player, page, "all");
    }

    @SuppressWarnings("deprecation")
    public void openMailbox(Player player, int page, String filter) {
        List<Letter> allLetters = getLetters(player.getUniqueId());

        List<Letter> playerLetters = switch (filter) {
            case "read" -> allLetters.stream().filter(Letter::isRead).toList();
            case "unread" -> allLetters.stream().filter(l -> !l.isRead()).toList();
            default -> allLetters;
        };

        String filterLabel = switch (filter) {
            case "read" -> " §8[§aLidas§8]";
            case "unread" -> " §8[§cNão Lidas§8]";
            default -> "";
        };

        int itemsPerPage = 45;
        int totalPages = Math.max(1, (int) Math.ceil((double) playerLetters.size() / itemsPerPage));
        page = Math.max(0, Math.min(page, totalPages - 1));

        String guiTitle = rawMsg("gui.title") + " §8- Pág " + (page + 1) + "/" + totalPages + filterLabel;
        Inventory gui = Bukkit.createInventory(null, 54, guiTitle);

        SimpleDateFormat dateFormat = new SimpleDateFormat("dd/MM/yyyy HH:mm");
        int startIndex = page * itemsPerPage;
        int endIndex = Math.min(startIndex + itemsPerPage, playerLetters.size());

        for (int i = startIndex; i < endIndex; i++) {
            Letter letter = playerLetters.get(i);
            ItemStack item = new ItemStack(letter.isRead() ? readMaterial : unreadMaterial);
            ItemMeta meta = item.getItemMeta();

            if (meta != null) {
                String nameKey = letter.isRead() ? "gui.letter-name-read" : "gui.letter-name-unread";
                meta.setDisplayName(rawMsg(nameKey).replace("{sender}", letter.getSenderName()));

                if (!letter.isRead()) {
                    meta.addEnchant(Enchantment.UNBREAKING, 1, true);
                    meta.addItemFlags(ItemFlag.HIDE_ENCHANTS);
                }

                List<String> lore = new ArrayList<>();
                lore.add("§8" + dateFormat.format(new Date(letter.getTimestamp())));
                lore.add("");

                String preview = letter.getContent().length() > 40
                    ? letter.getContent().substring(0, 40) + "..."
                    : letter.getContent();
                lore.add("§7\"" + preview + "\"");
                lore.add("");
                lore.add(rawMsg(letter.isRead() ? "gui.letter-lore-status-read" : "gui.letter-lore-status-unread"));
                lore.add("");
                lore.add(rawMsg("gui.letter-lore-click-read"));
                lore.add(rawMsg("gui.letter-lore-click-delete"));

                meta.getPersistentDataContainer().set(
                    new NamespacedKey(plugin, "letter_id"), PersistentDataType.STRING, letter.getId().toString());
                meta.setLore(lore);
                item.setItemMeta(meta);
            }
            gui.setItem(i - startIndex, item);
        }

        // Separadores
        ItemStack separator = new ItemStack(Material.BLACK_STAINED_GLASS_PANE);
        ItemMeta sepMeta = separator.getItemMeta();
        if (sepMeta != null) { sepMeta.setDisplayName(" "); separator.setItemMeta(sepMeta); }
        for (int slot = 45; slot < 54; slot++) gui.setItem(slot, separator);

        // Contadores
        int totalLetters = allLetters.size();
        int unreadCount = getUnreadCount(player.getUniqueId());
        int readCount = totalLetters - unreadCount;

        // Info (slot 46)
        ItemStack infoItem = new ItemStack(Material.BOOK);
        ItemMeta infoMeta = infoItem.getItemMeta();
        if (infoMeta != null) {
            infoMeta.setDisplayName(rawMsg("gui.info-title"));
            List<String> infoLore = new ArrayList<>();
            infoLore.add("");
            infoLore.add("§7Total de cartas: §f" + totalLetters);
            infoLore.add("§7Não lidas: §c" + unreadCount);
            infoLore.add("§7Lidas: §a" + readCount);
            infoLore.add("");
            infoLore.add("§7Página: §f" + (page + 1) + "/" + totalPages);
            String filterDisplay = switch (filter) {
                case "read" -> "§aLidas";
                case "unread" -> "§cNão Lidas";
                default -> "§fTodas";
            };
            infoLore.add("§7Filtro: " + filterDisplay);
            infoMeta.setLore(infoLore);
            infoItem.setItemMeta(infoMeta);
        }
        gui.setItem(46, infoItem);

        // Apagar Lidas (slot 47)
        ItemStack deleteReadItem = new ItemStack(Material.CAULDRON);
        ItemMeta deleteReadMeta = deleteReadItem.getItemMeta();
        if (deleteReadMeta != null) {
            deleteReadMeta.setDisplayName(rawMsg("gui.delete-read-button"));
            List<String> lore = new ArrayList<>();
            lore.add("§7Apaga §c" + readCount + " §7carta(s) lida(s).");
            lore.add(""); lore.add("§eClique para confirmar");
            deleteReadMeta.setLore(lore);
            setAction(deleteReadMeta, "ask_delete_all_read", page, filter);
            deleteReadItem.setItemMeta(deleteReadMeta);
        }
        gui.setItem(47, deleteReadItem);

        // Apagar Todas (slot 48)
        if (totalLetters > 0) {
            ItemStack deleteAllItem = new ItemStack(Material.TNT);
            ItemMeta deleteAllMeta = deleteAllItem.getItemMeta();
            if (deleteAllMeta != null) {
                deleteAllMeta.setDisplayName(rawMsg("gui.delete-all-button"));
                List<String> lore = new ArrayList<>();
                lore.add("§7Apaga §c" + totalLetters + " §7carta(s) permanentemente.");
                lore.add(""); lore.add("§eClique para confirmar");
                deleteAllMeta.setLore(lore);
                setAction(deleteAllMeta, "ask_delete_all", page, filter);
                deleteAllItem.setItemMeta(deleteAllMeta);
            }
            gui.setItem(48, deleteAllItem);
        }

        // Página Anterior (slot 45)
        if (page > 0) {
            ItemStack prev = new ItemStack(Material.ARROW);
            ItemMeta pm = prev.getItemMeta();
            if (pm != null) {
                pm.setDisplayName(rawMsg("gui.prev-page"));
                pm.getPersistentDataContainer().set(key("action"), PersistentDataType.STRING, "prev_page");
                pm.getPersistentDataContainer().set(key("page_target"), PersistentDataType.INTEGER, page - 1);
                pm.getPersistentDataContainer().set(key("filter"), PersistentDataType.STRING, filter);
                prev.setItemMeta(pm);
            }
            gui.setItem(45, prev);
        }

        // Próxima Página (slot 53)
        if (page < totalPages - 1) {
            ItemStack next = new ItemStack(Material.ARROW);
            ItemMeta nm = next.getItemMeta();
            if (nm != null) {
                nm.setDisplayName(rawMsg("gui.next-page"));
                nm.getPersistentDataContainer().set(key("action"), PersistentDataType.STRING, "next_page");
                nm.getPersistentDataContainer().set(key("page_target"), PersistentDataType.INTEGER, page + 1);
                nm.getPersistentDataContainer().set(key("filter"), PersistentDataType.STRING, filter);
                next.setItemMeta(nm);
            }
            gui.setItem(53, next);
        }

        // Fechar (slot 49)
        ItemStack closeBtn = new ItemStack(Material.BARRIER);
        ItemMeta closeMeta = closeBtn.getItemMeta();
        if (closeMeta != null) {
            closeMeta.setDisplayName(rawMsg("gui.close-button"));
            setAction(closeMeta, "close", page, filter);
            closeBtn.setItemMeta(closeMeta);
        }
        gui.setItem(49, closeBtn);

        // Silenciar (slot 50)
        boolean ignored = isIgnored(player.getUniqueId());
        ItemStack silenceBtn = new ItemStack(ignored ? Material.LIME_DYE : Material.RED_DYE);
        ItemMeta silenceMeta = silenceBtn.getItemMeta();
        if (silenceMeta != null) {
            silenceMeta.setDisplayName(rawMsg(ignored ? "gui.silence-on-button" : "gui.silence-off-button"));
            List<String> lore = new ArrayList<>();
            lore.add(ignored ? "§7Clique para voltar a receber cartas." : "§7Clique para parar de receber cartas.");
            silenceMeta.setLore(lore);
            setAction(silenceMeta, "toggle_silence", page, filter);
            silenceBtn.setItemMeta(silenceMeta);
        }
        gui.setItem(50, silenceBtn);

        // Mutar (slot 51)
        boolean muted = isMuted(player.getUniqueId());
        ItemStack muteBtn = new ItemStack(muted ? Material.JUKEBOX : Material.NOTE_BLOCK);
        ItemMeta muteMeta = muteBtn.getItemMeta();
        if (muteMeta != null) {
            muteMeta.setDisplayName(rawMsg(muted ? "gui.mute-on-button" : "gui.mute-off-button"));
            List<String> lore = new ArrayList<>();
            lore.add(muted ? "§7Clique para receber avisos sonoros." : "§7Clique para não receber avisos sonoros.");
            muteMeta.setLore(lore);
            setAction(muteMeta, "toggle_mute", page, filter);
            muteBtn.setItemMeta(muteMeta);
        }
        gui.setItem(51, muteBtn);

        // Filtro (slot 52)
        String nextFilter = switch (filter) {
            case "all" -> "read";
            case "read" -> "unread";
            default -> "all";
        };
        Material filterMaterial = switch (filter) {
            case "read" -> Material.EMERALD;
            case "unread" -> Material.REDSTONE;
            default -> Material.HOPPER;
        };
        String filterKey = switch (filter) {
            case "read" -> "gui.filter-read";
            case "unread" -> "gui.filter-unread";
            default -> "gui.filter-all";
        };
        ItemStack filterBtn = new ItemStack(filterMaterial);
        ItemMeta filterMeta = filterBtn.getItemMeta();
        if (filterMeta != null) {
            filterMeta.setDisplayName(rawMsg(filterKey));
            List<String> lore = new ArrayList<>();
            lore.add("§7Clique para alternar o filtro.");
            lore.add(""); lore.add("§8Ciclo: Todas → Lidas → Não Lidas");
            filterMeta.setLore(lore);
            filterMeta.getPersistentDataContainer().set(key("action"), PersistentDataType.STRING, "filter_cycle");
            filterMeta.getPersistentDataContainer().set(key("next_filter"), PersistentDataType.STRING, nextFilter);
            filterBtn.setItemMeta(filterMeta);
        }
        gui.setItem(52, filterBtn);

        player.openInventory(gui);
    }

    // ══════════════════════════════════════
    //        GUI - Confirmação
    // ══════════════════════════════════════

    public void openConfirmation(Player player, String deleteAction, int returnPage, String filter) {
        String titleKey = deleteAction.equals("delete_all") ? "gui.confirm-title-all" : "gui.confirm-title-read";
        Inventory gui = Bukkit.createInventory(null, 27, rawMsg(titleKey));

        ItemStack redGlass = new ItemStack(Material.RED_STAINED_GLASS_PANE);
        ItemMeta rgMeta = redGlass.getItemMeta();
        if (rgMeta != null) { rgMeta.setDisplayName(" "); redGlass.setItemMeta(rgMeta); }
        for (int i = 0; i < 27; i++) gui.setItem(i, redGlass);

        List<Letter> allLetters = getLetters(player.getUniqueId());
        int count = deleteAction.equals("delete_all")
            ? allLetters.size()
            : (int) allLetters.stream().filter(Letter::isRead).count();

        ItemStack infoItem = new ItemStack(Material.PAPER);
        ItemMeta infoMeta = infoItem.getItemMeta();
        if (infoMeta != null) {
            infoMeta.setDisplayName(deleteAction.equals("delete_all")
                ? "§4Apagar §l" + count + " §4carta(s)?"
                : "§cApagar §l" + count + " §ccarta(s) lida(s)?");
            List<String> lore = new ArrayList<>();
            lore.add(""); lore.add("§7Esta ação não pode ser desfeita!");
            infoMeta.setLore(lore);
            infoItem.setItemMeta(infoMeta);
        }
        gui.setItem(13, infoItem);

        // Confirmar (slot 11)
        ItemStack confirmItem = new ItemStack(Material.LIME_WOOL);
        ItemMeta confirmMeta = confirmItem.getItemMeta();
        if (confirmMeta != null) {
            confirmMeta.setDisplayName(rawMsg("gui.confirm-yes"));
            List<String> lore = new ArrayList<>();
            lore.add("§7Clique para apagar as cartas.");
            confirmMeta.setLore(lore);
            confirmMeta.getPersistentDataContainer().set(key("action"), PersistentDataType.STRING, "confirm_yes");
            confirmMeta.getPersistentDataContainer().set(key("confirm_action"), PersistentDataType.STRING, deleteAction);
            confirmMeta.getPersistentDataContainer().set(key("current_page"), PersistentDataType.INTEGER, returnPage);
            confirmMeta.getPersistentDataContainer().set(key("filter"), PersistentDataType.STRING, filter);
            confirmItem.setItemMeta(confirmMeta);
        }
        gui.setItem(11, confirmItem);

        // Cancelar (slot 15)
        ItemStack cancelItem = new ItemStack(Material.RED_WOOL);
        ItemMeta cancelMeta = cancelItem.getItemMeta();
        if (cancelMeta != null) {
            cancelMeta.setDisplayName(rawMsg("gui.confirm-no"));
            List<String> lore = new ArrayList<>();
            lore.add("§7Voltar para o correio.");
            cancelMeta.setLore(lore);
            setAction(cancelMeta, "confirm_no", returnPage, filter);
            cancelItem.setItemMeta(cancelMeta);
        }
        gui.setItem(15, cancelItem);

        player.openInventory(gui);
    }

    // ── Helpers para reduzir repetição de PersistentData ──

    private NamespacedKey key(String name) {
        return new NamespacedKey(plugin, name);
    }

    private void setAction(ItemMeta meta, String action, int page, String filter) {
        meta.getPersistentDataContainer().set(key("action"), PersistentDataType.STRING, action);
        meta.getPersistentDataContainer().set(key("current_page"), PersistentDataType.INTEGER, page);
        meta.getPersistentDataContainer().set(key("filter"), PersistentDataType.STRING, filter);
    }
}
