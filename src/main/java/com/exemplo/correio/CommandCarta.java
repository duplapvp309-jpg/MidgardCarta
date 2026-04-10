package com.exemplo.correio;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

public class CommandCarta implements CommandExecutor, TabCompleter {

    private final CorreioPlugin plugin;
    private final Map<UUID, Long> cooldowns = new HashMap<>();

    public CommandCarta(CorreioPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        MailManager mm = plugin.getMailManager();

        if (!(sender instanceof Player player)) {
            sender.sendMessage(mm.msg("only-players"));
            return true;
        }

        if (args.length < 2) {
            player.sendMessage(mm.msg("usage"));
            return true;
        }

        // Cooldown
        int cooldownSec = mm.getCooldownSeconds();
        if (cooldownSec > 0) {
            Long lastSend = cooldowns.get(player.getUniqueId());
            if (lastSend != null) {
                long secondsLeft = cooldownSec - (System.currentTimeMillis() - lastSend) / 1000;
                if (secondsLeft > 0) {
                    player.sendMessage(mm.msg("cooldown-wait").replace("{time}", String.valueOf(secondsLeft)));
                    return true;
                }
            }
        }

        // Verificar material na mão
        Material sendMaterial = mm.getSendMaterial();
        if (player.getInventory().getItemInMainHand().getType() != sendMaterial) {
            player.sendMessage(mm.msg("no-paper"));
            return true;
        }

        // Buscar jogador (online ou offline)
        String targetName = args[0];
        Player targetOnline = Bukkit.getPlayerExact(targetName);
        OfflinePlayer target;

        if (targetOnline != null) {
            // Verificar vanish (EssentialsX)
            if (isVanished(targetOnline) && !player.hasPermission("correio.admin")) {
                player.sendMessage(mm.msg("player-not-found"));
                return true;
            }
            target = targetOnline;
        } else {
            // Buscar offline pelo cache do servidor
            @SuppressWarnings("deprecation")
            OfflinePlayer offlineTarget = Bukkit.getOfflinePlayer(targetName);
            if (!offlineTarget.hasPlayedBefore() && !offlineTarget.isOnline()) {
                player.sendMessage(mm.msg("player-not-found"));
                return true;
            }
            target = offlineTarget;
        }

        UUID targetUUID = target.getUniqueId();

        // Não mandar para si mesmo
        if (targetUUID.equals(player.getUniqueId())) {
            player.sendMessage(mm.msg("self-send"));
            return true;
        }

        // Verificar se está ignorando
        if (mm.isIgnored(targetUUID)) {
            player.sendMessage(mm.msg("player-ignored"));
            return true;
        }

        // Verificar tamanho da caixa
        int maxMailbox = mm.getMaxMailboxSize();
        if (mm.getLetters(targetUUID).size() >= maxMailbox) {
            player.sendMessage(mm.msg("mailbox-full"));
            return true;
        }

        // Montar mensagem
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i < args.length; i++) {
            if (i > 1) sb.append(' ');
            sb.append(args[i]);
        }
        String message = sb.toString();

        // Verificar tamanho da mensagem
        int maxLen = mm.getMaxMessageLength();
        if (message.length() > maxLen) {
            player.sendMessage(mm.msg("message-too-long").replace("{max}", String.valueOf(maxLen)));
            return true;
        }

        // Enviar
        mm.sendLetter(player, targetUUID, message);
        cooldowns.put(player.getUniqueId(), System.currentTimeMillis());

        // Consumir o papel da mão
        player.getInventory().getItemInMainHand().setAmount(
            player.getInventory().getItemInMainHand().getAmount() - 1
        );

        String targetDisplayName = target.getName() != null ? target.getName() : targetName;
        player.sendMessage(mm.msg("sent-success").replace("{target}", targetDisplayName));
        player.playSound(player.getLocation(), org.bukkit.Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1f, 1.2f);

        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            String prefix = args[0].toLowerCase();
            return Bukkit.getOnlinePlayers().stream()
                .map(Player::getName)
                .filter(name -> name.toLowerCase().startsWith(prefix))
                .collect(Collectors.toList());
        }
        return Collections.emptyList();
    }

    private boolean isVanished(Player player) {
        try {
            com.earth2me.essentials.Essentials ess =
                (com.earth2me.essentials.Essentials) Bukkit.getPluginManager().getPlugin("Essentials");
            if (ess != null) {
                return ess.getUser(player).isVanished();
            }
        } catch (Exception ignored) {}
        return false;
    }
}
