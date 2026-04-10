package com.exemplo.correio;

import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

public class CommandCorreio implements CommandExecutor, TabCompleter {
    private final CorreioPlugin plugin;
    private static final List<String> SUBCOMMANDS = Arrays.asList("silenciar", "ajuda");

    public CommandCorreio(CorreioPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("§cApenas jogadores podem usar o correio.");
            return true;
        }

        if (args.length > 0) {
            switch (args[0].toLowerCase()) {
                case "silenciar" -> {
                    boolean isIgnored = plugin.getMailManager().toggleIgnored(player.getUniqueId());
                    if (isIgnored) {
                        player.sendMessage(getMsg("silence-on"));
                    } else {
                        player.sendMessage(getMsg("silence-off"));
                    }
                    return true;
                }
                case "ajuda" -> {
                    List<String> helpLines = plugin.getConfig().getStringList("messages.help");
                    for (String line : helpLines) {
                        player.sendMessage(line.replace("&", "§"));
                    }
                    return true;
                }
            }
        }

        try {
            plugin.getMailManager().openMailbox(player, 0);
        } catch (Exception e) {
            player.sendMessage("§cOcorreu um erro ao abrir o correio. Avise um administrador.");
            e.printStackTrace();
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            String prefix = args[0].toLowerCase();
            return SUBCOMMANDS.stream()
                    .filter(s -> s.startsWith(prefix))
                    .collect(Collectors.toList());
        }
        return Collections.emptyList();
    }

    private String getMsg(String key) {
        String prefix = plugin.getConfig().getString("messages.prefix", "&e[Correio] ");
        String msg = plugin.getConfig().getString("messages." + key, "Mensagem não configurada: " + key);
        return (prefix + msg).replace("&", "§");
    }
}
