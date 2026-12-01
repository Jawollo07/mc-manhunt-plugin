package de.jawollo07.manhunt.bedrock;

import de.jawollo07.manhunt.ManHuntPlugin;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.geysermc.cumulus.form.SimpleForm;
import org.geysermc.floodgate.api.FloodgateApi;

import java.util.List;
import java.util.function.IntConsumer;

/** Native Bedrock forms backed by Floodgate/Cumulus. */
public final class BedrockMenuService {
    private final ManHuntPlugin plugin;

    public BedrockMenuService(ManHuntPlugin plugin) {
        this.plugin = plugin;
    }

    public boolean isBedrock(Player player) {
        var floodgate = Bukkit.getPluginManager().getPlugin("floodgate");
        if (floodgate == null || !floodgate.isEnabled()) return false;
        try {
            return FloodgateApi.getInstance().isFloodgatePlayer(player.getUniqueId());
        } catch (IllegalStateException exception) {
            return false;
        }
    }

    public void show(Player player, String title, String content, List<String> buttons, IntConsumer action) {
        if (!player.isOnline() || !isBedrock(player)) return;
        SimpleForm.Builder builder = SimpleForm.builder()
                .title(clean(title, 32))
                .content(clean(content, 900));
        for (String button : buttons) builder.button(clean(button, 64));
        builder.validResultHandler((form, response) ->
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (player.isOnline()) action.accept(response.clickedButtonId());
                }));
        boolean sent = FloodgateApi.getInstance().sendForm(player.getUniqueId(), builder.build());
        if (!sent) player.sendMessage("§cDas Bedrock-Menü konnte nicht geöffnet werden. Nutze bitte /manhunt.");
    }

    public void message(Player player, String message) {
        if (player.isOnline()) player.sendMessage(message);
    }

    private String clean(String value, int maxLength) {
        String clean = value == null ? "" : value.replaceAll("§[0-9a-fk-or]", "")
                .replace("\\n", "\n").replace("\r", "").trim();
        return clean.length() <= maxLength ? clean : clean.substring(0, maxLength - 1) + "…";
    }
}
