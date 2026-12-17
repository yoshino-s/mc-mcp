package dev.mcmcp.mc;

import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;

/**
 * Tick-driven controller that holds movement KeyMappings for a bounded number of ticks
 * and automatically releases them when the timer expires.
 */
public final class InputHoldController {
    private boolean active = false;
    private int remainingTicks = 0;
    private boolean forward, backward, left, right, jump, sneak, sprint, attack, use;

    public synchronized void setMove(boolean forward, boolean backward, boolean left, boolean right,
                                     boolean jump, boolean sneak, boolean sprint, int durationTicks) {
        setInputs(forward, backward, left, right, jump, sneak, sprint, false, false, durationTicks);
    }

    public synchronized void setInputs(boolean forward, boolean backward, boolean left, boolean right,
                                       boolean jump, boolean sneak, boolean sprint,
                                       boolean attack, boolean use, int durationTicks) {
        if (durationTicks <= 0) {
            releaseAll();
            return;
        }
        this.forward = forward;
        this.backward = backward;
        this.left = left;
        this.right = right;
        this.jump = jump;
        this.sneak = sneak;
        this.sprint = sprint;
        this.attack = attack;
        this.use = use;
        this.remainingTicks = durationTicks;
        this.active = true;
        applyKeys(true);
    }

    public synchronized void onClientTick() {
        if (!active) return;
        if (remainingTicks <= 0) {
            releaseAll();
            return;
        }
        applyKeys(true);
        remainingTicks--;
    }

    public synchronized void releaseAll() {
        if (!active) return;
        active = false;
        remainingTicks = 0;
        forward = backward = left = right = jump = sneak = sprint = attack = use = false;
        applyKeys(false);
    }

    private void applyKeys(boolean hold) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.options == null) return;
        Options opt = mc.options;
        opt.keyUp.setDown(hold && forward);
        opt.keyDown.setDown(hold && backward);
        opt.keyLeft.setDown(hold && left);
        opt.keyRight.setDown(hold && right);
        opt.keyJump.setDown(hold && jump);
        opt.keyShift.setDown(hold && sneak);
        opt.keySprint.setDown(hold && sprint);
        opt.keyAttack.setDown(hold && attack);
        opt.keyUse.setDown(hold && use);
    }
}
