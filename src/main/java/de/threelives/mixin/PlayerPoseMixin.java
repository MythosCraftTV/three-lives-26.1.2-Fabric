package de.threelives.mixin;

import de.threelives.ThreeLivesMod;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Player.class)
public abstract class PlayerPoseMixin {
    @Inject(method = "updatePlayerPose", at = @At("HEAD"), cancellable = true)
    private void threeLives$keepDownedPose(CallbackInfo ci) {
        if ((Object) this instanceof ServerPlayer player && ThreeLivesMod.isDowned(player.getUUID())) {
            player.setPose(Pose.SWIMMING);
            ci.cancel();
        }
    }
}
