package fr.contraintessmp.net;

import fr.contraintessmp.ContraintesSmp;
import io.netty.buffer.ByteBuf;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.codec.PacketCodecs;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

/** Paquets serveur → client. Le contenu est du JSON : simple à faire évoluer et à déboguer. */
public final class ShineNet {
    private ShineNet() {}

    /** État du HUD (chrono, niveau, contraintes de chaque joueur). Envoyé environ 1 fois par seconde. */
    public record HudPayload(String json) implements CustomPayload {
        public static final CustomPayload.Id<HudPayload> ID =
            new CustomPayload.Id<>(Identifier.of(ContraintesSmp.MOD_ID, "hud"));
        public static final PacketCodec<ByteBuf, HudPayload> CODEC =
            PacketCodecs.string(262144).xmap(HudPayload::new, HudPayload::json);

        @Override
        public CustomPayload.Id<? extends CustomPayload> getId() { return ID; }
    }

    /** Lance (ou annule) l'animation de roulette. Le résultat est décidé par le serveur. */
    public record RoulettePayload(String json) implements CustomPayload {
        public static final CustomPayload.Id<RoulettePayload> ID =
            new CustomPayload.Id<>(Identifier.of(ContraintesSmp.MOD_ID, "roulette"));
        public static final PacketCodec<ByteBuf, RoulettePayload> CODEC =
            PacketCodecs.string(262144).xmap(RoulettePayload::new, RoulettePayload::json);

        @Override
        public CustomPayload.Id<? extends CustomPayload> getId() { return ID; }
    }

    /** Événements de partie (démarrage, pause, niveau débloqué, roulette épuisée) : bannières et sons côté client. */
    public record EventPayload(String json) implements CustomPayload {
        public static final CustomPayload.Id<EventPayload> ID =
            new CustomPayload.Id<>(Identifier.of(ContraintesSmp.MOD_ID, "event"));
        public static final PacketCodec<ByteBuf, EventPayload> CODEC =
            PacketCodecs.string(262144).xmap(EventPayload::new, EventPayload::json);

        @Override
        public CustomPayload.Id<? extends CustomPayload> getId() { return ID; }
    }

    public static void registerPayloads() {
        PayloadTypeRegistry.playS2C().register(HudPayload.ID, HudPayload.CODEC);
        PayloadTypeRegistry.playS2C().register(RoulettePayload.ID, RoulettePayload.CODEC);
        PayloadTypeRegistry.playS2C().register(EventPayload.ID, EventPayload.CODEC);
    }
}
