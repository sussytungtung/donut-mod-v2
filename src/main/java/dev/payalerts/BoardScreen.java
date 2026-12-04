package dev.payalerts;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.PlayerFaceRenderer;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.List;

/** Scrollable list of top payers. Open with /payboard, close with Esc. */
public class BoardScreen extends Screen {
    private static final int ROW = 28;
    private final Leaderboard board;
    private double scroll;

    public BoardScreen(Leaderboard board) {
        super(Component.literal("Top payers"));
        this.board = board;
    }

    private int maxScroll() { return Math.max(0, board.top().size() * ROW - (height - 60)); }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        scroll = Math.max(0, Math.min(maxScroll(), scroll - scrollY * ROW));
        return true;
    }

    @Override
    public boolean isPauseScreen() { return false; }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
        super.render(g, mouseX, mouseY, delta);
        int panel = Math.min(320, width - 20), left = (width - panel) / 2, top = 34, bottom = height - 20;
        g.fill(left - 4, 8, left + panel + 4, bottom + 4, 0xE00B0F14);
        g.drawCenteredString(font, "TOP PAYERS  (scroll for more)", width / 2, 18, 0xFFFFD43B);
        List<Leaderboard.Entry> list = board.top();
        if (list.isEmpty()) g.drawCenteredString(font, "No payments yet. Try /payboard demo", width / 2, height / 2, 0xFFFFFFFF);
        scroll = Math.min(scroll, maxScroll());
        g.enableScissor(left, top, left + panel, bottom);
        for (int i = 0; i < list.size(); i++) {
            Leaderboard.Entry e = list.get(i);
            int y = top + i * ROW - (int) scroll;
            if (y + ROW < top || y > bottom) continue;
            int medal = i == 0 ? 0xFFFFD43B : i == 1 ? 0xFFCED4DA : i == 2 ? 0xFFE8935A : 0xFF5C6773;
            g.fill(left, y, left + panel, y + ROW - 3, 0xFF18202A);
            g.fill(left, y, left + 3, y + ROW - 3, medal);
            g.drawString(font, "#" + (i + 1), left + 8, y + 9, medal, true);
            PlayerFaceRenderer.draw(g, PayAlerts.skin(minecraft, e.name()), left + 34, y + 3, 19);
            g.drawString(font, e.name(), left + 60, y + 3, 0xFFFFFFFF, true);
            g.drawString(font, Leaderboard.rank(e.total()), left + 60, y + 14, 0xFFB197FC, true);
            String total = "$" + PayAlerts.money(e.total());
            g.drawString(font, total, left + panel - 6 - font.width(total), y + 9, 0xFF69DB7C, true);
        }
        g.disableScissor();
    }
}
