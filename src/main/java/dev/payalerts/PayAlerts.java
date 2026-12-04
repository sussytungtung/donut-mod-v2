package dev.payalerts;

import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.PlayerFaceRenderer;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.entity.player.PlayerSkin;

import java.util.*;

public class PayAlerts implements ClientModInitializer {
    // Each scene looks different. Bigger payments move to a new one.
    private enum Scene { DING, FIREWORKS, RAIN, SHOCKWAVE, LIGHTNING, VORTEX, CHEST, PLANE, METEOR, BLACK_HOLE, SUPERNOVA }

    private static Scene scene(double a) {
        if (a >= 1e9) return Scene.SUPERNOVA;
        if (a >= 500e6) return Scene.BLACK_HOLE;
        if (a >= 200e6) return Scene.METEOR;
        if (a >= 100e6) return Scene.PLANE;
        if (a >= 70e6) return Scene.CHEST;
        if (a >= 55e6) return Scene.VORTEX;
        if (a >= 40e6) return Scene.LIGHTNING;
        if (a >= 25e6) return Scene.SHOCKWAVE;
        if (a >= 10e6) return Scene.RAIN;
        if (a >= 5e6) return Scene.FIREWORKS;
        return Scene.DING;
    }

    private static final int BURST = 25; // tick when the chest opens or the impact hits

    private static final class Spark { float x, y, vx, vy, g; int life, color, w, h; Item item; }

    private static final double MEGA = 250e6;   // everything goes wild from here
    private static final int LENGTH = 100;   // 5 seconds
    private static final int MAX_CARDS = 5;

    private static final class Card {
        final PayParser.Payment payment; final String label; int age;
        Card(PayParser.Payment payment, String label) { this.payment = payment; this.label = label; }
    }

    private final Map<Item, ItemStack> stacks = new HashMap<>();
    private final List<Card> cards = new ArrayList<>();   // newest last
    private PayParser.Payment next;                       // biggest payment waiting for a show
    private Leaderboard board;
    private Screen openNext;
    private boolean flashes = true;
    private int combo, comboTime;
    private double comboTotal;
    private final List<Spark> sparks = new ArrayList<>();
    private final Random random = new Random();
    private PayParser.Payment current;
    private Scene kind;
    private int tier, age;

    @Override
    public void onInitializeClient() {
        board = new Leaderboard(FabricLoader.getInstance().getConfigDir().resolve("donutpayalerts-leaderboard.properties"));
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (overlay || !onDonut()) return;
            PayParser.Payment p = PayParser.parse(message.getString());
            if (p == null) return;
            board.add(p.name(), p.amount());   // every payment counts, even small ones
            if (PayParser.tier(p.amount()) > 0)
                receive(p, "#" + board.place(p.name()) + " " + Leaderboard.rank(board.total(p.name())));
        });
        // /paytest 5, /paytest 150m, /paytest 1b, /paytest combo : preview without real money
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, access) -> {
            dispatcher.register(ClientCommandManager.literal("paytest").then(
                    ClientCommandManager.argument("amount", StringArgumentType.word()).executes(ctx -> {
                        String text = StringArgumentType.getString(ctx, "amount");
                        if (text.equalsIgnoreCase("combo")) {
                            int[] millions = {1, 3, 7, 15, 120};
                            for (int i = 0; i < millions.length; i++) test("Player" + (i + 1), millions[i] + "M");
                        } else {
                            test(Minecraft.getInstance().getUser().getName(), text.matches("[0-9.]+") ? text + "M" : text);
                        }
                        return 1;
                    })));
            dispatcher.register(ClientCommandManager.literal("payboard")
                    .executes(ctx -> { openNext = new BoardScreen(board); return 1; })
                    .then(ClientCommandManager.literal("demo").executes(ctx -> {
                        Leaderboard demo = new Leaderboard(null);
                        for (int i = 1; i <= 20; i++) demo.add("Player" + i, 1.5e9 / (i * i));
                        openNext = new BoardScreen(demo);
                        return 1;
                    })));
            dispatcher.register(ClientCommandManager.literal("payflash").executes(ctx -> {
                flashes = !flashes;
                ctx.getSource().sendFeedback(Component.literal("Screen flashes " + (flashes ? "on" : "off")));
                return 1;
            }));
        });
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("donutpayalerts", "alert"), this::render);
    }

    private static boolean onDonut() {
        var server = Minecraft.getInstance().getCurrentServer();
        return server != null && server.ip.toLowerCase().contains("donutsmp");
    }

    private static void play(Minecraft mc, SoundEvent sound, float pitch) {
        mc.getSoundManager().play(SimpleSoundInstance.forUI(sound, pitch, 1.0f));
    }

    private void test(String name, String amount) {
        PayParser.Payment p = PayParser.parse(name + " paid you $" + amount);
        if (p != null && PayParser.tier(p.amount()) > 0) receive(p, "TEST " + Leaderboard.rank(p.amount()));
    }

    /** Every payment gets its own card. The big show goes to the largest one. */
    private void receive(PayParser.Payment p, String label) {
        cards.add(new Card(p, label));
        if (cards.size() > MAX_CARDS) cards.remove(0);
        combo = comboTime > 0 ? combo + 1 : 1;
        comboTotal = comboTime > 0 ? comboTotal + p.amount() : p.amount();
        comboTime = LENGTH;
        if (current == null || p.amount() > current.amount()) start(p);
        else if (next == null || p.amount() > next.amount()) next = p;
    }

    private void start(PayParser.Payment p) {
        current = p;
        tier = PayParser.tier(p.amount());
        kind = scene(p.amount());
        age = 0;
        sparks.clear();
    }

    private void tick(Minecraft mc) {
        if (openNext != null) { mc.setScreen(openNext); openNext = null; }
        if (comboTime > 0) comboTime--;
        // one ding per new card, spaced out so a burst goes ding ding ding
        for (int i = 0; i < cards.size(); i++) {
            Card c = cards.get(i);
            if (c.age == 0) {
                play(mc, SoundEvents.NOTE_BLOCK_BELL.value(), Math.min(2f, 1.2f + i * 0.2f));
                c.age = 1;
                for (int j = i + 1; j < cards.size(); j++)
                    if (cards.get(j).age == 0) cards.get(j).age = -4 * (j - i) + 1;
                break;
            }
        }
        for (Card c : cards) if (c.age != 0) c.age = c.age == -1 ? 0 : c.age + 1;
        cards.removeIf(c -> c.age > LENGTH);
        if (current == null) return;
        age++;
        int w = mc.getWindow().getGuiScaledWidth(), h = mc.getWindow().getGuiScaledHeight();
        float cx = w / 2f, cy = h / 3f;
        boolean live = age < LENGTH - 15;

        // extra confetti: the bigger the payment, the thicker the storm
        int hype = (int) Math.max(1, Math.log10(current.amount() / 1e5) * 3);
        if (live && tier >= 2) {
            for (int i = 0; i < hype; i++)
                add(random.nextBoolean() ? 0 : w, h, 0, -4 - random.nextFloat() * 5, 45,
                        0xFF000000 | java.awt.Color.HSBtoRGB(random.nextFloat(), 0.75f, 1f), 3, 5, 0.15f);
            for (Spark s : sparks) if (s.vx == 0 && s.h == 5) s.vx = (s.x <= 0 ? 1 : -1) * (1 + random.nextFloat() * 5);
        }
        if (age == BURST && tier >= 3) burst(cx, cy, 20 * hype, 4f + hype / 3f, 0xFFFFFFFF, 30, 3, 0.05f);

        bigSounds(mc);
        if (current.amount() >= MEGA) megaTick(mc, w, h);

        switch (kind) {
            case DING -> { }
            case FIREWORKS -> {
                if (age == 8) play(mc, SoundEvents.PLAYER_LEVELUP, 1.0f);
                if (live && age % 10 == 1) firework(mc, w, h);
            }
            case RAIN -> {
                if (age == 8) play(mc, SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 1.0f);
                if (live) if (age % 2 == 0)
                    drop(Items.EMERALD, random.nextInt(Math.max(1, w)), -10, 0, 4, 70, 18, 0.05f);
            }
            case SHOCKWAVE -> {
                if (live && age % 20 == 1) {
                    burst(cx, cy, 90, 5f, 0xFF66D9E8, 30, 3, 0);
                    scatter(Items.DIAMOND, cx, cy, 14, 6f, 40, 18, 0.1f);
                    play(mc, SoundEvents.FIREWORK_ROCKET_LARGE_BLAST, 0.9f);
                }
            }
            case LIGHTNING -> {
                if (live && age % 16 == 1) {
                    play(mc, SoundEvents.LIGHTNING_BOLT_THUNDER, 1.2f);
                    burst(cx, cy, 30, 3f, 0xFFB197FC, 20, 2, 0.05f);
                }
            }
            case VORTEX -> {
                if (age == 1) play(mc, SoundEvents.PORTAL_TRAVEL, 1.4f);
                if (age == 60) play(mc, SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 1.0f);
            }
            case CHEST -> {
                if (age == 10) play(mc, SoundEvents.CHEST_OPEN, 0.8f);
                if (age == BURST) {
                    play(mc, SoundEvents.GENERIC_EXPLODE.value(), 1.0f);
                    play(mc, SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 1.0f);
                }
                if (age >= BURST && live) {
                    int count = 3 + (int) Math.min(6, current.amount() / 100e6);
                    for (int i = 0; i < count; i++)
                        drop(i % 3 == 0 ? Items.GOLD_INGOT : Items.GOLD_NUGGET, cx, h * 0.55f, (random.nextFloat() - 0.5f) * 11, -4 - random.nextFloat() * 6, 50, 16, 0.4f);
                    if (age % 6 == 0) play(mc, SoundEvents.EXPERIENCE_ORB_PICKUP, 0.8f + random.nextFloat());
                }
            }
            case PLANE -> {
                if (age == 10) play(mc, SoundEvents.TNT_PRIMED, 1.0f);
                if (age == BURST) {
                    play(mc, SoundEvents.GENERIC_EXPLODE.value(), 0.8f);
                    burst(cx, h * 0.62f, 130, 8f, 0xFFFF922B, 30, 6, 0.05f);
                    burst(cx, h * 0.62f, 90, 5f, 0xFFFFE066, 30, 5, 0);
                    burst(cx, h * 0.62f, 70, 3f, 0xB0555555, 55, 9, -0.05f);
                    scatter(Items.EMERALD, cx, h * 0.62f, 40, 10f, 60, 20, 0.35f);
                    scatter(Items.GOLD_INGOT, cx, h * 0.62f, 30, 9f, 60, 20, 0.35f);
                }
                if (age > BURST && live) {
                    for (int i = 0; i < 2; i++)
                        drop(random.nextBoolean() ? Items.EMERALD : Items.GOLD_INGOT, random.nextInt(Math.max(1, w)), -10,
                                random.nextFloat() - 0.5f, 3 + random.nextFloat() * 3, 60, 18, 0.08f);
                    if (age % 7 == 0) play(mc, SoundEvents.EXPERIENCE_ORB_PICKUP, 0.8f + random.nextFloat());
                }
            }
            case METEOR -> {
                if (age == BURST) {
                    scatter(Items.MAGMA_BLOCK, cx, h * 0.6f, 24, 9f, 55, 22, 0.4f);
                    play(mc, SoundEvents.GENERIC_EXPLODE.value(), 0.6f);
                    burst(cx, h * 0.6f, 250, 8f, 0xFFFF922B, 60, 4, 0.1f);
                    burst(cx, h * 0.6f, 150, 5f, 0xFFFFD43B, 60, 3, 0.1f);
                }
                if (age < BURST) {
                    burst(meteorX(w, age), meteorY(h, age), 6, 1.5f, 0xFFFF6B35, 15, 4, 0);
                    scatter(Items.FIRE_CHARGE, meteorX(w, age), meteorY(h, age), 1, 1.5f, 12, 16, 0);
                }
                if (age > BURST && live && age % 12 == 0) firework(mc, w, h);
            }
            case BLACK_HOLE -> {
                if (age == BURST) {
                    burst(cx, cy, 200, 9f, 0xFFFFD43B, 70, 4, 0.08f);
                    scatter(Items.GOLD_BLOCK, cx, cy, 30, 10f, 60, 20, 0.3f);
                    burst(cx, cy, 150, 6f, 0xFFDA77F2, 70, 3, 0);
                }
                if (age > BURST && live) {
                    if (age % 8 == 0) firework(mc, w, h);
                    for (int i = 0; i < 4; i++)
                        add(random.nextInt(Math.max(1, w)), h + 4, (random.nextFloat() - 0.5f) * 2, -4 - random.nextFloat() * 4,
                                60, 0xFFFFE066, 4, 4, 0.12f);
                }
            }
            case SUPERNOVA -> {
                if (age == 1) play(mc, SoundEvents.BEACON_ACTIVATE, 0.6f);
                if (age == BURST) {
                    play(mc, SoundEvents.ENDER_DRAGON_GROWL, 1.0f);
                    play(mc, SoundEvents.GENERIC_EXPLODE.value(), 0.5f);
                    for (int i = 0; i < 5; i++)
                        burst(cx, cy, 120, 3f + i * 2, 0xFF000000 | java.awt.Color.HSBtoRGB(i / 5f, 0.6f, 1f), 70, 3, 0);
                }
                if (age == BURST) {
                    scatter(Items.NETHER_STAR, cx, cy, 24, 8f, 65, 22, 0);
                    scatter(Items.DIAMOND, cx, cy, 40, 11f, 65, 18, 0.1f);
                }
                if (age > BURST && live && age % 5 == 0) firework(mc, w, h);
            }
        }
        for (Spark s : sparks) { s.x += s.vx; s.y += s.vy; s.vy += s.g; s.life--; }
        sparks.removeIf(s -> s.life <= 0);
        if (age >= LENGTH) {
            current = null;
            sparks.clear();
            if (next != null) { start(next); next = null; }
        }
    }

    /** Extra chaos for 250M and up: a chain of explosions showering totems. */
    private void megaTick(Minecraft mc, int w, int h) {
        if (age == 3) play(mc, SoundEvents.END_PORTAL_SPAWN, 1.6f);
        if (age <= BURST || age > LENGTH - 20 || age % 7 != 0) return;
        float x = w * (0.1f + random.nextFloat() * 0.8f), y = h * (0.1f + random.nextFloat() * 0.6f);
        burst(x, y, 60, 6f, 0xFFFF922B, 25, 5, 0.05f);
        burst(x, y, 40, 3f, 0xFFFFFFFF, 18, 4, 0);
        scatter(Items.TOTEM_OF_UNDYING, x, y, 8, 8f, 35, 20, 0.35f);
        play(mc, SoundEvents.GENERIC_EXPLODE.value(), 0.8f + random.nextFloat() * 0.6f);
        if (age % 21 == 0) play(mc, SoundEvents.LIGHTNING_BOLT_THUNDER, 1.4f);
    }

    private void megaDraw(GuiGraphics g, Minecraft mc, float t, int w, int h) {
        float cx = w / 2f, cy = h / 3f, in = Math.min(1f, t / 8f);
        int bar = (int) (h * 0.07f * in);                       // movie bars
        g.fill(0, 0, w, bar, 0xE0000000);
        g.fill(0, h - bar, w, h, 0xE0000000);
        if (t > BURST) {
            for (int ring = 0; ring < 3; ring++) {              // rolling shockwaves
                float r = ((t - BURST + ring * 12) % 36) / 36f * w * 0.65f;
                for (int i = 0; i < 64; i++) {
                    double a = i * Math.PI / 32;
                    square(g, cx + (float) Math.cos(a) * r, cy + (float) Math.sin(a) * r * 0.6f, 4,
                            0xFF000000 | java.awt.Color.HSBtoRGB(i / 64f + t / 30f, 0.7f, 1f));
                }
            }
            for (int i = 0; i < 8; i++) {                       // orbiting trophies
                double a = t / 10 + i * Math.PI / 4;
                item(g, i % 2 == 0 ? Items.DRAGON_HEAD : Items.END_CRYSTAL,
                        cx + (float) Math.cos(a) * w * 0.36f, cy + (float) Math.sin(a) * h * 0.22f, 34, 0);
            }
        }
        // the payer's face slams in with a banner
        String text = current.name() + " WENT CRAZY";
        float size = 1.5f + (1 - in) * 4f;
        int width = mc.font.width(text) + 22;
        g.pose().pushMatrix();
        g.pose().translate(cx, h * 0.86f);
        g.pose().scale(size, size);
        g.fill(-width / 2 - 4, -5, width / 2 + 4, 13, 0xE00B0F14);
        PlayerFaceRenderer.draw(g, skin(mc, current.name()), -width / 2, -4, 16);
        g.drawString(mc.font, text, -width / 2 + 22, 0, 0xFFFFD43B, true);
        g.pose().popMatrix();
    }

    private void bigSounds(Minecraft mc) {
        switch (kind) {
            case PLANE -> {
                if (age < BURST && age % 4 == 1) play(mc, SoundEvents.PHANTOM_FLAP, 0.5f);
                if (age == BURST + 2) play(mc, SoundEvents.TOTEM_USE, 1.3f);
                if (age == BURST + 20) play(mc, SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 1.0f);
            }
            case CHEST -> {
                if (age < BURST && age % 5 == 0) play(mc, SoundEvents.AMETHYST_BLOCK_CHIME, 0.6f + age / 40f);
                if (age == BURST + 2) play(mc, SoundEvents.TOTEM_USE, 1.2f);
                if (age == BURST + 30) play(mc, SoundEvents.FIREWORK_ROCKET_TWINKLE, 1.0f);
            }
            case METEOR -> {
                if (age == 1) play(mc, SoundEvents.WITHER_SPAWN, 1.4f);
                if (age % 8 == 0 && age < BURST) play(mc, SoundEvents.FIREWORK_ROCKET_LAUNCH, 0.5f);
                if (age == BURST) {
                    play(mc, SoundEvents.LIGHTNING_BOLT_IMPACT, 0.6f);
                    play(mc, SoundEvents.ANVIL_LAND, 0.5f);
                }
                if (age == BURST + 25) play(mc, SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 1.0f);
            }
            case BLACK_HOLE -> {
                if (age == 1) play(mc, SoundEvents.END_PORTAL_SPAWN, 1.2f);
                if (age < BURST && age % 6 == 0) play(mc, SoundEvents.RESPAWN_ANCHOR_CHARGE, 0.5f + age / 30f);
                if (age == BURST) {
                    play(mc, SoundEvents.WARDEN_SONIC_BOOM, 0.8f);
                    play(mc, SoundEvents.GENERIC_EXPLODE.value(), 0.7f);
                }
                if (age == BURST + 22) {
                    play(mc, SoundEvents.ANVIL_LAND, 0.7f);
                    play(mc, SoundEvents.TOTEM_USE, 1.0f);
                    play(mc, SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 0.9f);
                }
            }
            case SUPERNOVA -> {
                if (age < BURST && age % 8 == 0) play(mc, SoundEvents.RESPAWN_ANCHOR_CHARGE, 0.5f + age / 40f);
                if (age == BURST) {
                    play(mc, SoundEvents.WARDEN_SONIC_BOOM, 0.6f);
                    play(mc, SoundEvents.LIGHTNING_BOLT_THUNDER, 0.7f);
                }
                if (age == BURST + 20) play(mc, SoundEvents.TOTEM_USE, 0.8f);
                if (age == BURST + 45) {
                    play(mc, SoundEvents.ENDER_DRAGON_DEATH, 1.2f);
                    play(mc, SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 0.8f);
                }
            }
            default -> { }
        }
    }

    private void drop(Item item, float x, float y, float vx, float vy, int life, int size, float gravity) {
        if (sparks.stream().filter(p -> p.item != null).count() >= 220) return;   // keeps the frame rate up
        int before = sparks.size();
        add(x, y, vx, vy, life, 0, size, size, gravity);
        if (sparks.size() > before) sparks.get(before).item = item;
    }

    private void scatter(Item item, float x, float y, int count, float speed, int life, int size, float gravity) {
        for (int i = 0; i < count; i++) {
            double a = random.nextDouble() * Math.PI * 2, v = speed * (0.3 + 0.7 * random.nextDouble());
            drop(item, x, y, (float) (Math.cos(a) * v), (float) (Math.sin(a) * v), life, size, gravity);
        }
    }

    /** Draws a real Minecraft item or block, centred, using the textures in your game. */
    private void item(GuiGraphics g, Item type, float x, float y, float size, float angle) {
        g.pose().pushMatrix();
        g.pose().translate(x, y);
        g.pose().rotate(angle);
        g.pose().scale(size / 16f, size / 16f);
        g.renderItem(stacks.computeIfAbsent(type, ItemStack::new), -8, -8);
        g.pose().popMatrix();
    }

    /** A blocky bomber, nose to the right. */
    private void plane(GuiGraphics g, float x, float y, float t) {
        for (int i = -4; i <= 3; i++) item(g, Items.IRON_BLOCK, x + i * 15, y, 24, 0);
        item(g, Items.GLASS, x + 60, y, 22, 0);
        item(g, Items.IRON_BLOCK, x - 60, y - 17, 22, 0);      // tail fin
        item(g, Items.RED_CONCRETE, x - 66, y - 33, 20, 0);
        for (int i = 1; i <= 3; i++) {                           // wings
            item(g, Items.LIGHT_GRAY_CONCRETE, x + 4 - i * 11, y - i * 10, 20, 0);
            item(g, Items.LIGHT_GRAY_CONCRETE, x + 4 - i * 11, y + i * 12, 22, 0);
        }
        item(g, Items.IRON_BARS, x + 76, y, 26, t * 1.3f);      // propeller
        item(g, Items.CAMPFIRE, x - 82, y, 18, 0);               // engine trail
    }

    private void firework(Minecraft mc, int w, int h) {
        int color = 0xFF000000 | java.awt.Color.HSBtoRGB(random.nextFloat(), 0.7f, 1f);
        burst(20 + random.nextInt(Math.max(1, w - 40)), 15 + random.nextInt(Math.max(1, h / 2)), 30, 3f, color, 25, 2, 0.08f);
        play(mc, SoundEvents.FIREWORK_ROCKET_BLAST, 0.8f + random.nextFloat() * 0.5f);
    }

    private void burst(float x, float y, int count, float speed, int color, int life, int size, float gravity) {
        for (int i = 0; i < count; i++) {
            double a = random.nextDouble() * Math.PI * 2, v = speed * (0.3 + 0.7 * random.nextDouble());
            add(x, y, (float) (Math.cos(a) * v), (float) (Math.sin(a) * v), life, color, size, size, gravity);
        }
    }

    private static float meteorX(int w, float t) { return w * 0.05f + w * 0.45f * Math.min(1f, t / BURST); }
    private static float meteorY(int h, float t) { return h * 0.6f * Math.min(1f, t / BURST); }

    private void add(float x, float y, float vx, float vy, int life, int color, int w, int h, float gravity) {
        if (sparks.size() > 1500) return;
        Spark s = new Spark();
        s.x = x; s.y = y; s.vx = vx; s.vy = vy; s.life = life; s.color = color; s.w = w; s.h = h; s.g = gravity;
        sparks.add(s);
    }

    private void render(GuiGraphics g, DeltaTracker delta) {
        Minecraft mc = Minecraft.getInstance();
        if (current == null) { drawCards(g, mc, delta); return; }
        float t = age + delta.getGameTimeDeltaPartialTick(false);
        int w = g.guiWidth(), h = g.guiHeight();

        float cx = w / 2f, cy = h / 3f;
        boolean live = age < LENGTH - 5;

        if (live) {
            switch (kind) {
                case FIREWORKS, RAIN -> dollar(g, mc, cx, cy, 6f, t);
                case SHOCKWAVE -> {
                    rays(g, cx, cy, t / 40f, 8, w, 0x3066D9E8);
                    dollar(g, mc, cx, cy, 8f, t);
                }
                case LIGHTNING -> {
                    if (flashes && age % 16 < 5) {
                        g.fill(0, 0, w, h, 0x30B197FC);
                        bolt(g, w * 0.2f, cy, age / 16);
                        bolt(g, w * 0.8f, cy, age / 16 + 99);
                    }
                    dollar(g, mc, cx, cy, 8f, t);
                }
                case VORTEX -> {
                    for (int i = 0; i < 60; i++) {
                        double r = 12 + ((i * 4.3 - t * 3) % 140 + 140) % 140, a = i * 0.9 + t / 8;
                        item(g, i % 2 == 0 ? Items.ENDER_PEARL : Items.AMETHYST_SHARD,
                                cx + (float) (Math.cos(a) * r), cy + (float) (Math.sin(a) * r * 0.6), 8 + (float) r / 10, (float) a);
                    }
                    item(g, Items.ENDER_EYE, cx, cy, 64, t / 6);
                }
                case CHEST -> {
                    if (age >= BURST) rays(g, cx, h * 0.55f, t / 30f, 12, w, 0x35FFD43B);
                    float shake = age > 8 && age < BURST ? (age % 2) * 6 - 3 : 0;
                    if (age >= BURST) item(g, Items.GOLD_BLOCK, cx, h * 0.55f - 34, 42, (float) Math.sin(t / 4) * 0.2f);
                    item(g, Items.CHEST, cx + shake, h * 0.55f, age < BURST ? 70 + t : 100, shake / 30);
                }
                case PLANE -> {
                    float ground = h * 0.62f, speed = (w + 200) / 60f;
                    if (age >= BURST) rays(g, cx, ground, t / 25f, 12, w, 0x35FF922B);
                    if (age >= 10 && age < BURST) {
                        float k = (t - 10) / (BURST - 10f), fromX = -100 + speed * 10, fromY = h * 0.2f + 20;
                        item(g, Items.TNT, fromX + (cx - fromX) * k, fromY + (ground - fromY) * k * k, 34, k * 3);
                    }
                    plane(g, -100 + speed * t, h * 0.2f + (float) Math.sin(t / 5) * 3, t);
                }
                case METEOR -> {
                    if (age < BURST) item(g, Items.MAGMA_BLOCK, meteorX(w, t), meteorY(h, t), 64, t / 3);
                    else rays(g, cx, h * 0.6f, t / 50f, 10, w, 0x30FF6B35);
                }
                case BLACK_HOLE -> {
                    if (age < BURST) {
                        g.fill(0, 0, w, h, 0x90000000);
                        for (int i = 0; i < 70; i++) {
                            double r = (20 + (i * 11) % 220) * (1 - 0.9 * t / BURST), a = i * 0.7 + t * t / 120;
                            item(g, i % 3 == 0 ? Items.DIAMOND : Items.GOLD_INGOT,
                                    cx + (float) (Math.cos(a) * r), cy + (float) (Math.sin(a) * r * 0.5), 15, (float) a);
                        }
                        square(g, cx, cy, 10 + t * 0.7f, 0xFF000000);
                    } else {
                        rays(g, cx, cy, t / 30f, 16, w, 0x35FFD43B);
                        rays(g, cx, cy, -t / 20f, 8, w, 0x30DA77F2);
                        if (age > BURST + 22 && age % 20 < 4) {
                            bolt(g, w * 0.15f, h * 0.6f, age / 20);
                            bolt(g, w * 0.85f, h * 0.6f, age / 20 + 50);
                        }
                        float drop = Math.min(1f, (t - BURST) / 22f);
                        crown(g, cx, -60 + (cy + 60) * drop * drop);
                    }
                }
                case SUPERNOVA -> {
                    if (age < BURST) {
                        g.fill(0, 0, w, h, (int) (150 * t / BURST) << 24);
                        item(g, Items.NETHER_STAR, cx, cy, 16 + t * 3, t / 4);
                    } else {
                        rays(g, cx, cy, t / 25f, 14, w, 0x35FFFFFF);
                        rays(g, cx, cy, -t / 35f, 9, w, 0x35FFD43B);
                        item(g, Items.NETHER_STAR, cx, cy, 70 + (float) Math.sin(t / 3) * 10, t / 12);
                    }
                }
                default -> { }
            }
        }

        for (Spark s : sparks) {
            if (s.item != null) { item(g, s.item, s.x, s.y, s.w, (s.x + s.y) / 40f); continue; }
            g.fill((int) s.x, (int) s.y, (int) s.x + s.w, (int) s.y + s.h, s.color);
        }

        // white flash at the moment of impact
        if (flashes && (kind == Scene.CHEST || kind == Scene.PLANE || kind == Scene.METEOR || kind == Scene.BLACK_HOLE || kind == Scene.SUPERNOVA) && age >= BURST && age < BURST + 10)
            g.fill(0, 0, w, h, (int) Math.max(0, 200 - (t - BURST) * 20) << 24 | 0xFFFFFF);

        boolean revealed = (kind != Scene.CHEST && kind != Scene.PLANE && kind != Scene.METEOR && kind != Scene.BLACK_HOLE && kind != Scene.SUPERNOVA) || age >= BURST;
        if (tier >= 2 && live && revealed) {
            float since = kind == Scene.CHEST || kind == Scene.PLANE || kind == Scene.METEOR || kind == Scene.BLACK_HOLE || kind == Scene.SUPERNOVA ? t - BURST : t;
            double shown = current.amount() * Math.max(0.05, Math.min(1.0, since / 30.0));
            String big = "$" + (shown >= 1e9 ? money(shown).replace("B", " BILL") : money(shown));
            float size = Math.min(2f + tier * 0.4f, 5f) + Math.max(0f, 8 - since) * 0.4f;
            size = Math.min(size, (w - 20f) / Math.max(1, mc.font.width(big)));
            float shake = since < 35 ? Math.min(tier, 8) * 0.6f : 0;
            g.pose().pushMatrix();
            g.pose().translate(cx + (random.nextFloat() - 0.5f) * shake, h * 0.7f + (random.nextFloat() - 0.5f) * shake);
            g.pose().scale(size, size);
            g.drawString(mc.font, big, -mc.font.width(big) / 2, 0,
                    tier >= 5 ? 0xFF000000 | java.awt.Color.HSBtoRGB(t / 30f, 0.45f, 1f) : 0xFFFFD43B, true);
            g.pose().popMatrix();
            // glowing screen edges for 25M and up
            if (tier >= 4) {
                int rgb = java.awt.Color.HSBtoRGB(t / 40f, 0.8f, 1f) & 0xFFFFFF;
                for (int i = 0; i < 6; i++) {
                    int c = (110 - i * 18) << 24 | rgb, a = i * 3, b = a + 3;
                    g.fill(0, a, w, b, c); g.fill(0, h - b, w, h - a, c);
                    g.fill(a, 0, b, h, c); g.fill(w - b, 0, w - a, h, c);
                }
            }
        }
        if (current.amount() >= MEGA && live) megaDraw(g, mc, t, w, h);
        if (combo >= 2 && comboTime > 0) {
            String text = "COMBO x" + combo + "  +$" + money(comboTotal);
            g.pose().pushMatrix();
            g.pose().translate(cx, h * 0.12f);
            float size = 1.6f + Math.max(0, comboTime - (LENGTH - 8)) * 0.15f;
            g.pose().scale(size, size);
            g.drawString(mc.font, text, -mc.font.width(text) / 2, 0, 0xFFFF922B, true);
            g.pose().popMatrix();
        }
        drawCards(g, mc, delta);
    }

    private void drawCards(GuiGraphics g, Minecraft mc, DeltaTracker delta) {
        int w = g.guiWidth(), y = 6;
        for (int i = cards.size() - 1; i >= 0; i--) {
            Card c = cards.get(i);
            if (c.age <= 0) continue;
            float t = c.age + delta.getGameTimeDeltaPartialTick(false);
            float slide = Math.max(0f, Math.min(1f, Math.min(t / 5f, (LENGTH - t) / 8f)));
            String line = "paid you $" + money(c.payment.amount());
            int cardW = 44 + Math.max(mc.font.width(c.payment.name()), Math.max(mc.font.width(line), mc.font.width(c.label)));
            int x = w - (int) ((cardW + 6) * slide);
            g.fill(x - 1, y - 1, x + cardW + 1, y + 35, c.age < 8 ? 0xFFFFFFFF : 0xFFFFD43B);
            g.fill(x, y, x + cardW, y + 34, 0xF00B0F14);
            PlayerFaceRenderer.draw(g, skin(mc, c.payment.name()), x + 5, y + 5, 24);
            g.drawString(mc.font, c.payment.name(), x + 36, y + 3, 0xFFFFFFFF, true);
            g.drawString(mc.font, line, x + 36, y + 13, 0xFF69DB7C, true);
            g.drawString(mc.font, c.label, x + 36, y + 23, 0xFFB197FC, true);
            y += 38;
        }
    }

    private static void dollar(GuiGraphics g, Minecraft mc, float x, float y, float size, float t) {
        float spin = (float) Math.cos(t / 4f);
        if (Math.abs(spin) < 0.05f) spin = 0.05f;
        g.pose().pushMatrix();
        g.pose().translate(x, y);
        g.pose().scale(size * spin, size);
        g.drawString(mc.font, "$", -3, -4, 0xFFFFD43B, true);
        g.pose().popMatrix();
    }

    private static void square(GuiGraphics g, float x, float y, float size, int color) {
        int half = Math.max(1, (int) (size / 2));
        g.fill((int) x - half, (int) y - half, (int) x + half, (int) y + half, color);
    }

    private static void rays(GuiGraphics g, float x, float y, float angle, int count, int reach, int color) {
        for (int i = 0; i < count; i++) {
            g.pose().pushMatrix();
            g.pose().translate(x, y);
            g.pose().rotate(angle + (float) (i * Math.PI * 2 / count));
            g.fill(0, -4, reach, 4, color);
            g.pose().popMatrix();
        }
    }

    private static void bolt(GuiGraphics g, float x, float bottom, int seed) {
        Random r = new Random(seed);
        for (int y = 0; y < bottom + 40; y += 8) {
            float next = x + r.nextInt(21) - 10;
            g.fill((int) Math.min(x, next), y, (int) Math.max(x, next) + 3, y + 3, 0xFFFFFFFF);
            g.fill((int) next, y, (int) next + 3, y + 8, 0xFFFFFFFF);
            x = next;
        }
    }

    private void crown(GuiGraphics g, float x, float y) {
        for (int i = -3; i <= 3; i++) item(g, Items.GOLD_BLOCK, x + i * 20, y + 22, 32, 0);
        for (int p = -1; p <= 1; p++) {
            int tall = p == 0 ? 3 : 2;
            for (int r = 0; r < tall; r++) item(g, Items.GOLD_BLOCK, x + p * 56, y + 2 - r * 19, 28, 0);
            item(g, Items.DIAMOND_BLOCK, x + p * 56, y + 2 - tall * 19, 24, 0);
            item(g, p == 0 ? Items.REDSTONE_BLOCK : Items.LAPIS_BLOCK, x + p * 28, y + 23, 17, 0);
        }
    }

    static PlayerSkin skin(Minecraft mc, String name) {
        if (mc.getConnection() != null) {
            PlayerInfo info = mc.getConnection().getPlayerInfo(name);
            if (info != null) return info.getSkin();
        }
        return DefaultPlayerSkin.get(UUID.nameUUIDFromBytes(name.getBytes()));
    }

    static String money(double v) {
        String[] units = {"M", "B", "T"};
        double n = v / 1e6;
        int i = 0;
        while (n >= 1000 && i < 2) { n /= 1000; i++; }
        return new java.text.DecimalFormat("0.##").format(n) + units[i];
    }
}
