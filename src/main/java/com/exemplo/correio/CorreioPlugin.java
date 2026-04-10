package com.exemplo.correio;

import org.bukkit.plugin.java.JavaPlugin;

public class CorreioPlugin extends JavaPlugin {

    private static CorreioPlugin instance;
    private MailManager mailManager;

    @Override
    public void onEnable() {
        instance = this;

        // Salva config padrão se não existir
        saveDefaultConfig();

        // Inicializa o gerenciador de dados
        this.mailManager = new MailManager(this);
        this.mailManager.log("SISTEMA", "Servidor/Plugin Iniciado");

        // Registra comandos com tab completion
        CommandCarta cmdCarta = new CommandCarta(this);
        var cartaCmd = getCommand("carta");
        if (cartaCmd != null) {
            cartaCmd.setExecutor(cmdCarta);
            cartaCmd.setTabCompleter(cmdCarta);
        }

        CommandCorreio cmdCorreio = new CommandCorreio(this);
        var correioCmd = getCommand("correio");
        if (correioCmd != null) {
            correioCmd.setExecutor(cmdCorreio);
            correioCmd.setTabCompleter(cmdCorreio);
        }

        // Registra eventos
        getServer().getPluginManager().registerEvents(new PlayerListener(this), this);

        getLogger().info("MidgardCorreio ativado com sucesso!");
    }

    @Override
    public void onDisable() {
        if (mailManager != null) {
            mailManager.log("SISTEMA", "Servidor/Plugin Desligado");
            mailManager.shutdown();
        }
        getLogger().info("MidgardCorreio desativado.");
    }

    public void reloadPluginConfig() {
        reloadConfig();
        if (mailManager != null) {
            mailManager.loadConfigCache();
        }
    }

    public MailManager getMailManager() {
        return mailManager;
    }

    public static CorreioPlugin getInstance() {
        return instance;
    }
}
