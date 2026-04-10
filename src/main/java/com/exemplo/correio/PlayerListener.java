package com.exemplo.correio;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.UUID;

public class PlayerListener implements Listener {

    private final CorreioPlugin plugin;

    public PlayerListener(CorreioPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();

        // Notificação com delay para não se perder com mensagens de login
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (!player.isOnline()) return;

            int unread = plugin.getMailManager().getUnreadCount(player.getUniqueId());
            if (unread > 0) {
                List<String> lines = plugin.getConfig().getStringList("messages.join-notification");
                if (!lines.isEmpty()) {
                    for (String line : lines) {
                        player.sendMessage(line.replace("&", "§").replace("{count}", String.valueOf(unread)));
                    }
                } else {
                    player.sendMessage("§e[Correio] §fVocê tem §a" + unread + " §fcarta(s) não lida(s)! Use §b/correio");
                }
                player.playSound(player.getLocation(), org.bukkit.Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.7f, 1f);
            }
        }, 40L); // 2 segundos de delay
    }

    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        String title = event.getView().getTitle();
        boolean isMailbox = title.contains("Correio");
        boolean isConfirm = title.contains("Apagar");

        if (!isMailbox && !isConfirm) return;

        event.setCancelled(true);

        if (event.getCurrentItem() == null || event.getCurrentItem().getType() == Material.AIR) return;

        Player player = (Player) event.getWhoClicked();
        ItemStack item = event.getCurrentItem();

        if (!item.hasItemMeta()) return;

        var container = item.getItemMeta().getPersistentDataContainer();
        var actionKey = new NamespacedKey(plugin, "action");

        if (!container.has(actionKey, PersistentDataType.STRING)) {
            // Pode ser clique em carta (na mailbox)
            if (isMailbox) handleLetterClick(event, player, container);
            return;
        }

        String action = container.get(actionKey, PersistentDataType.STRING);

        switch (action) {
            case "close" -> player.closeInventory();

            case "toggle_silence" -> {
                boolean nowIgnored = plugin.getMailManager().toggleIgnored(player.getUniqueId());
                player.playSound(player.getLocation(), org.bukkit.Sound.UI_BUTTON_CLICK, 1f, 1f);
                player.sendMessage(getMsg(nowIgnored ? "silence-on" : "silence-off"));
                reopenMailbox(player, container);
            }

            case "toggle_mute" -> {
                boolean nowMuted = plugin.getMailManager().toggleMuted(player.getUniqueId());
                player.playSound(player.getLocation(), org.bukkit.Sound.UI_BUTTON_CLICK, 1f, 1f);
                player.sendMessage(getMsg(nowMuted ? "mute-on" : "mute-off"));
                reopenMailbox(player, container);
            }

            case "ask_delete_all_read" -> {
                int page = getPageFromContainer(container);
                String filter = getFilterFromContainer(container);
                player.playSound(player.getLocation(), org.bukkit.Sound.UI_BUTTON_CLICK, 1f, 1f);
                plugin.getMailManager().openConfirmation(player, "delete_all_read", page, filter);
            }

            case "ask_delete_all" -> {
                int page = getPageFromContainer(container);
                String filter = getFilterFromContainer(container);
                player.playSound(player.getLocation(), org.bukkit.Sound.UI_BUTTON_CLICK, 1f, 1f);
                plugin.getMailManager().openConfirmation(player, "delete_all", page, filter);
            }

            case "confirm_yes" -> {
                var confirmActionKey = new NamespacedKey(plugin, "confirm_action");
                String confirmAction = container.has(confirmActionKey, PersistentDataType.STRING)
                    ? container.get(confirmActionKey, PersistentDataType.STRING) : "";

                if ("delete_all_read".equals(confirmAction)) {
                    int deleted = plugin.getMailManager().deleteAllRead(player.getUniqueId());
                    player.playSound(player.getLocation(), org.bukkit.Sound.ENTITY_ITEM_BREAK, 1f, 0.8f);
                    player.sendMessage(getMsg("all-read-deleted").replace("{count}", String.valueOf(deleted)));
                } else if ("delete_all".equals(confirmAction)) {
                    int deleted = plugin.getMailManager().deleteAll(player.getUniqueId());
                    player.playSound(player.getLocation(), org.bukkit.Sound.ENTITY_ITEM_BREAK, 1f, 0.6f);
                    player.sendMessage(getMsg("all-deleted").replace("{count}", String.valueOf(deleted)));
                }

                String filter = getFilterFromContainer(container);
                plugin.getMailManager().openMailbox(player, 0, filter);
            }

            case "confirm_no" -> {
                int page = getPageFromContainer(container);
                String filter = getFilterFromContainer(container);
                player.playSound(player.getLocation(), org.bukkit.Sound.UI_BUTTON_CLICK, 1f, 1f);
                plugin.getMailManager().openMailbox(player, page, filter);
            }

            case "filter_cycle" -> {
                var nextFilterKey = new NamespacedKey(plugin, "next_filter");
                String nextFilter = container.has(nextFilterKey, PersistentDataType.STRING)
                    ? container.get(nextFilterKey, PersistentDataType.STRING) : "all";
                player.playSound(player.getLocation(), org.bukkit.Sound.UI_BUTTON_CLICK, 0.7f, 1.2f);
                plugin.getMailManager().openMailbox(player, 0, nextFilter);
            }

            case "next_page", "prev_page" -> {
                var pageKey = new NamespacedKey(plugin, "page_target");
                if (container.has(pageKey, PersistentDataType.INTEGER)) {
                    int targetPage = container.get(pageKey, PersistentDataType.INTEGER);
                    String filter = getFilterFromContainer(container);
                    player.playSound(player.getLocation(), org.bukkit.Sound.UI_BUTTON_CLICK, 0.5f, 1f);
                    plugin.getMailManager().openMailbox(player, targetPage, filter);
                }
            }
        }
    }

    private void handleLetterClick(InventoryClickEvent event, Player player,
                                    org.bukkit.persistence.PersistentDataContainer container) {
        var letterKey = new NamespacedKey(plugin, "letter_id");
        if (!container.has(letterKey, PersistentDataType.STRING)) return;

        String idStr = container.get(letterKey, PersistentDataType.STRING);
        UUID letterId = UUID.fromString(idStr);

        if (event.isRightClick()) {
            plugin.getMailManager().deleteLetter(player.getUniqueId(), letterId);
            player.playSound(player.getLocation(), org.bukkit.Sound.UI_BUTTON_CLICK, 1f, 0.8f);
            player.sendMessage(getMsg("letter-deleted"));

            int currentPage = getCurrentPage(event);
            String filter = getCurrentFilter(event);
            plugin.getMailManager().openMailbox(player, currentPage, filter);
            return;
        }

        // Ler carta (clique esquerdo)
        plugin.getMailManager().getLetters(player.getUniqueId()).stream()
            .filter(l -> l.getId().equals(letterId))
            .findFirst()
            .ifPresent(letter -> {
                player.closeInventory();
                SimpleDateFormat dateFormat = new SimpleDateFormat("dd/MM/yyyy 'às' HH:mm");

                String readHeader = plugin.getConfig().getString("messages.read-header", "&e━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━").replace("&", "§");
                String readFrom = plugin.getConfig().getString("messages.read-from", "&6✉ Carta de &f{sender}").replace("&", "§");
                String readFooter = plugin.getConfig().getString("messages.read-footer", "&e━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━").replace("&", "§");

                player.sendMessage(readHeader);
                player.sendMessage(readFrom.replace("{sender}", letter.getSenderName()));
                player.sendMessage("§8" + dateFormat.format(new Date(letter.getTimestamp())));
                player.sendMessage("");
                player.sendMessage("§f" + letter.getContent());
                player.sendMessage("");
                player.sendMessage(readFooter);

                player.playSound(player.getLocation(), org.bukkit.Sound.ITEM_BOOK_PAGE_TURN, 1f, 1f);

                if (!letter.isRead()) {
                    plugin.getMailManager().markAsRead(player.getUniqueId(), letter);
                }
            });
    }

    private void reopenMailbox(Player player, org.bukkit.persistence.PersistentDataContainer container) {
        int currentPage = getPageFromContainer(container);
        String filter = getFilterFromContainer(container);
        plugin.getMailManager().openMailbox(player, currentPage, filter);
    }

    private int getPageFromContainer(org.bukkit.persistence.PersistentDataContainer container) {
        var pageKey = new NamespacedKey(plugin, "current_page");
        if (container.has(pageKey, PersistentDataType.INTEGER)) {
            return container.get(pageKey, PersistentDataType.INTEGER);
        }
        return 0;
    }

    private String getFilterFromContainer(org.bukkit.persistence.PersistentDataContainer container) {
        var filterKey = new NamespacedKey(plugin, "filter");
        if (container.has(filterKey, PersistentDataType.STRING)) {
            return container.get(filterKey, PersistentDataType.STRING);
        }
        return "all";
    }

    private int getCurrentPage(InventoryClickEvent event) {
        ItemStack closeBtn = event.getInventory().getItem(49);
        if (closeBtn != null && closeBtn.hasItemMeta()) {
            return getPageFromContainer(closeBtn.getItemMeta().getPersistentDataContainer());
        }
        return 0;
    }

    private String getCurrentFilter(InventoryClickEvent event) {
        ItemStack closeBtn = event.getInventory().getItem(49);
        if (closeBtn != null && closeBtn.hasItemMeta()) {
            return getFilterFromContainer(closeBtn.getItemMeta().getPersistentDataContainer());
        }
        return "all";
    }

    private String getMsg(String key) {
        String prefix = plugin.getConfig().getString("messages.prefix", "&e[Correio] ");
        String msg = plugin.getConfig().getString("messages." + key, "");
        return (prefix + msg).replace("&", "§");
    }
}
