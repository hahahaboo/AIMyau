package myau.util;

import net.minecraft.client.Minecraft;
import net.minecraft.network.Packet;
import net.minecraft.network.play.server.S02PacketChat;
import net.minecraft.network.play.server.S45PacketTitle;
import net.minecraft.scoreboard.ScoreObjective;
import net.minecraft.scoreboard.ScorePlayerTeam;
import net.minecraft.scoreboard.Scoreboard;
import net.minecraft.util.StringUtils;

import java.util.ArrayList;
import java.util.stream.Collectors;

public class ServerUtil {
    private static final Minecraft mc = Minecraft.getMinecraft();

    private static String stripColor(final String s) {
        if (s.isEmpty()) {
            return s;
        }
        final char[] array = StringUtils.stripControlCodes(s).toCharArray();
        final StringBuilder sb = new StringBuilder();
        for (final char c : array) {
            if (c < '\u007f' && c > '\u0014') {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    public static ArrayList<String> getScoreboardLines() {
        if (ServerUtil.mc.theWorld == null) {
            return new ArrayList<>();
        }
        Scoreboard scoreboard = ServerUtil.mc.theWorld.getScoreboard();
        if (scoreboard == null) {
            return new ArrayList<>();
        }
        ScoreObjective scoreObjective = scoreboard.getObjectiveInDisplaySlot(1);
        if (scoreObjective == null) {
            return new ArrayList<>();
        }
        return (ArrayList<String>) scoreboard.getSortedScores(scoreObjective).stream().map(score -> ScorePlayerTeam.formatPlayerName(scoreboard.getPlayersTeam(score.getPlayerName()), score.getPlayerName())).collect(Collectors.toList());
    }

    public static boolean isHypixel() {
        ArrayList<String> arrayList = ServerUtil.getScoreboardLines();
        if (arrayList.isEmpty()) return false;
        if (arrayList.get(0).equals("§ewww.hypixel.ne🎂§et")) return true;
        return arrayList.get(0).equals("§ewww.hypixel.ne§g§et");
    }

    public static boolean hasPlayerCountInfo() {
        for (String s : ServerUtil.getScoreboardLines()) {
            if (!s.matches(".*Players: §a\\d+/\\d+.*")) continue;
            return true;
        }
        return false;
    }

    public static boolean isBedwarsStart(net.minecraft.network.Packet<?> packet) {
        if (!isHypixel() || !(packet instanceof net.minecraft.network.play.server.S02PacketChat)) {
            return false;
        }
        S02PacketChat chatPacket = (S02PacketChat) packet;
        String stripped = stripColor(chatPacket.getChatComponent().getUnformattedText()).trim();
        return stripped.contains("Protect your bed and destroy the enemy beds.");
    }

    public static boolean isDuelStart(net.minecraft.network.Packet<?> packet) {
        if (!isHypixel() || !(packet instanceof net.minecraft.network.play.server.S02PacketChat)) {
            return false;
        }
        S02PacketChat chatPacket = (S02PacketChat) packet;
        String stripped = stripColor(chatPacket.getChatComponent().getUnformattedText()).trim();
        return stripped.contains("Eliminate your opponents!");
    }

    public static boolean isGameWin(net.minecraft.network.Packet<?> packet) {
        if (!isHypixel() || !(packet instanceof net.minecraft.network.play.server.S45PacketTitle)) {
            return false;
        }
        S45PacketTitle titlePacket = (S45PacketTitle) packet;
        if (titlePacket.getType() != S45PacketTitle.Type.TITLE || titlePacket.getMessage() == null) {
            return false;
        }
        String stripped = stripColor(titlePacket.getMessage().getUnformattedText()).trim();
        return stripped.equalsIgnoreCase("VICTORY!");
    }
}
