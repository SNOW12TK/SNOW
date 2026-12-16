/*
 * Copyright (c) 2014-2026 Wurst-Imperium and contributors.
 *
 * This source code is subject to the terms of the GNU General Public
 * License, version 3. If a copy of the GPL was not distributed with this
 * file, You can obtain one at: https://www.gnu.org/licenses/gpl-3.0.txt
 */
package net.wurstclient.hacks;

import java.util.List;
import java.util.function.Predicate;

import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.wurstclient.Category;
import net.wurstclient.SearchTags;
import net.wurstclient.events.UpdateListener;
import net.wurstclient.hack.Hack;
import net.wurstclient.settings.CheckboxSetting;
import net.wurstclient.settings.SliderSetting;
import net.wurstclient.settings.SliderSetting.ValueDisplay;
import net.wurstclient.util.BlockUtils;
import net.wurstclient.util.EntityUtils;
import net.wurstclient.util.InventoryUtils;

/**
 * MACEElytra: automated Wind Charge launch, Elytra approach from above, and
 * a reach- and cooldown-limited strike on the selected player.
 *
 * Everything goes through normal client actions (use item, attack, inventory
 * clicks, look direction). Nothing is spoofed, and every action is rate
 * limited. Layout of this file:
 * 1. settings 2. tick loop 3. targeting 4. equipment 5. flight state machine
 * 6. emergency Ender Pearl recovery 7. world/safety helpers
 */
@SearchTags({"mace elytra", "MACEElytra", "elytra combat"})
public final class MACEElytraHack extends Hack implements UpdateListener
{
	// ---------------------------------------------------------------- 1.
	// settings
	
	private final CheckboxSetting autoElytra = new CheckboxSetting(
		"Auto Elytra",
		"Equip an Elytra when launching or when falling from a height, and fly the approach toward the target.",
		true);
	
	private final CheckboxSetting autoChestplate = new CheckboxSetting(
		"Auto Chestplate", "Put a chestplate back on after landing.", true);
	
	private final CheckboxSetting autoWindCharge = new CheckboxSetting(
		"Auto Wind Charge",
		"Keep a Wind Charge in the offhand, use it to launch and to boost when flying low.",
		true);
	
	private final CheckboxSetting autoEnderPearl = new CheckboxSetting(
		"Auto Ender Pearl",
		"Keep an Ender Pearl in the main hand and throw it toward the last safe ground spot if you are about to fall into lava, the void or to your death.",
		true);
	
	private final CheckboxSetting autoTarget = new CheckboxSetting(
		"Auto Target",
		"Pick the best player target by distance and visibility. Required for the Elytra approach.",
		true);
	
	private final SliderSetting attackDistance = new SliderSetting(
		"Attack Distance",
		"Distance at which the strike is attempted. Never goes beyond your vanilla reach.",
		3, 1, 6, 0.5, ValueDisplay.DECIMAL);
	
	private final SliderSetting flightSpeed = new SliderSetting("Flight Speed",
		"How fast the module turns while gliding. Higher is more aggressive.",
		1, 0.3, 2, 0.1, ValueDisplay.DECIMAL);
	
	private final SliderSetting targetRange = new SliderSetting("Target Range",
		"Maximum distance for selecting a player target.", 32, 4, 64, 1,
		ValueDisplay.INTEGER);
	
	private final CheckboxSetting safetyMode = new CheckboxSetting(
		"Safety Mode",
		"Do nothing while a container is open, refuse to launch at low health or over lava/void, never swap armor while gliding.",
		true);
	
	private final SliderSetting minHealth = new SliderSetting("Min Health",
		"Safety Mode: below this health (hearts x2) the module will not launch and ends any flight.",
		8, 1, 20, 1, ValueDisplay.INTEGER);
	
	private final SliderSetting approachHeight =
		new SliderSetting("Approach Height",
			"How far above the target the module tries to get before diving.",
			14, 6, 40, 1, ValueDisplay.INTEGER);
	
	private final SliderSetting actionDelay = new SliderSetting("Action Delay",
		"Minimum ticks between inventory clicks and attacks. Raise it on laggy servers.",
		4, 1, 20, 1, ValueDisplay.INTEGER);
	
	// ----------------------------------------------------------------
	// constants
	
	private static final int CHEST_MENU_SLOT = 6;
	private static final int TARGET_INTERVAL = 3;
	private static final double OCCLUDED_PENALTY = 4;
	private static final double SWITCH_RATIO = 0.7;
	private static final int SCAN_DEPTH = 64;
	private static final int VOID_MARGIN = 12;
	private static final int PEARL_COOLDOWN = 25;
	private static final int WIND_COOLDOWN = 15;
	private static final int SEQUENCE_COOLDOWN = 60;
	private static final int MAX_FLIGHT_TICKS = 400;
	private static final int LAUNCH_TIMEOUT = 40;
	private static final double MAX_TURN_DEGREES = 10;
	private static final double PEARL_MAX_ERROR = 6;
	
	private static final List<Item> CHESTPLATES =
		List.of(Items.NETHERITE_CHESTPLATE, Items.DIAMOND_CHESTPLATE,
			Items.IRON_CHESTPLATE, Items.CHAINMAIL_CHESTPLATE,
			Items.GOLDEN_CHESTPLATE, Items.LEATHER_CHESTPLATE);
	
	private enum State
	{
		IDLE,
		LAUNCH,
		FLY
	}
	
	private enum Ground
	{
		SOLID,
		WATER,
		LAVA,
		VOID
	}
	
	private record Landing(Ground kind, double drop)
	{}
	
	// ---------------------------------------------------------------- state
	
	private State state = State.IDLE;
	private Entity target;
	private Vec3 lastSafePos;
	private boolean striking;
	private boolean danger;
	
	private int tickCount;
	private int stateTicks;
	private int airTicks;
	private int groundTicks;
	private int glideLostTicks;
	private int invCooldown;
	private int actionCooldown;
	private int windCooldown;
	private int pearlCooldown;
	private int sequenceCooldown;
	
	public MACEElytraHack()
	{
		super("MACEElytra");
		setCategory(Category.COMBAT);
		addSetting(autoElytra);
		addSetting(autoChestplate);
		addSetting(autoWindCharge);
		addSetting(autoEnderPearl);
		addSetting(autoTarget);
		addSetting(attackDistance);
		addSetting(flightSpeed);
		addSetting(targetRange);
		addSetting(safetyMode);
		addSetting(minHealth);
		addSetting(approachHeight);
		addSetting(actionDelay);
	}
	
	@Override
	protected void onEnable()
	{
		resetState();
		EVENTS.add(UpdateListener.class, this);
	}
	
	@Override
	protected void onDisable()
	{
		EVENTS.remove(UpdateListener.class, this);
		resetState();
	}
	
	// ---------------------------------------------------------------- 2. tick
	// loop
	
	@Override
	public void onUpdate()
	{
		try
		{
			tick();
			
		}catch(RuntimeException e)
		{
			// A failing hack must never take the client down or spam errors.
			System.err.println("MACEElytra crashed, disabling it.");
			e.printStackTrace();
			setEnabled(false);
		}
	}
	
	private void tick()
	{
		if(MC.player == null || MC.level == null || MC.gameMode == null)
		{
			resetState();
			return;
		}
		
		updateCounters();
		
		if(autoTarget.isChecked())
			updateTarget();
		else
			target = null;
		
		if(safetyMode.isChecked()
			&& MC.gui.screen() instanceof AbstractContainerScreen)
			return;
		
		trackSafeGround();
		danger = autoEnderPearl.isChecked() && detectDanger();
		
		if(tryRecovery())
			return;
		
		manageEquipment();
		runFlight();
	}
	
	private void updateCounters()
	{
		tickCount++;
		if(MC.player.onGround())
		{
			groundTicks++;
			airTicks = 0;
		}else
		{
			airTicks++;
			groundTicks = 0;
		}
		
		invCooldown = Math.max(0, invCooldown - 1);
		actionCooldown = Math.max(0, actionCooldown - 1);
		windCooldown = Math.max(0, windCooldown - 1);
		pearlCooldown = Math.max(0, pearlCooldown - 1);
		sequenceCooldown = Math.max(0, sequenceCooldown - 1);
	}
	
	private void resetState()
	{
		state = State.IDLE;
		target = null;
		lastSafePos = null;
		striking = false;
		danger = false;
		tickCount = stateTicks = airTicks = groundTicks = glideLostTicks = 0;
		invCooldown = actionCooldown =
			windCooldown = pearlCooldown = sequenceCooldown = 0;
	}
	
	private void endSequence(int cooldown)
	{
		state = State.IDLE;
		stateTicks = 0;
		glideLostTicks = 0;
		striking = false;
		sequenceCooldown = cooldown;
	}
	
	// ---------------------------------------------------------------- 3.
	// targeting
	
	private boolean isValidTarget(Entity entity)
	{
		double range = targetRange.getValue();
		return entity != null && entity.isAlive() && !entity.isRemoved()
			&& EntityUtils.distanceToHitboxSq(entity) <= range * range;
	}
	
	private double score(Entity entity)
	{
		double distSq = EntityUtils.distanceToHitboxSq(entity);
		boolean visible =
			BlockUtils.hasLineOfSight(entity.getBoundingBox().getCenter());
		return distSq * (visible ? 1 : OCCLUDED_PENALTY);
	}
	
	private void updateTarget()
	{
		boolean valid = isValidTarget(target);
		if(!valid)
			target = null;
		
		// Re-scan only every few ticks, and never swap targets mid-attack.
		if(valid && (tickCount % TARGET_INTERVAL != 0 || state != State.IDLE))
			return;
		
		Entity best = null;
		double bestScore = Double.MAX_VALUE;
		double rangeSq = targetRange.getValue() * targetRange.getValue();
		
		for(Entity e : EntityUtils.getMeleeAttackableEntities().toList())
		{
			if(!(e instanceof Player) || e == MC.player
				|| !EntityUtils.IS_ATTACKABLE_MELEE.test(e)
				|| EntityUtils.distanceToHitboxSq(e) > rangeSq)
				continue;
			
			double s = score(e);
			if(s < bestScore)
			{
				best = e;
				bestScore = s;
			}
		}
		
		// Hysteresis: only switch away from a still-valid target when the new
		// one is clearly better, so the target does not flicker.
		if(valid && best != null && bestScore >= score(target) * SWITCH_RATIO)
			return;
		
		target = best;
	}
	
	// ---------------------------------------------------------------- 4.
	// equipment
	
	private void manageEquipment()
	{
		if(autoElytra.isChecked() || autoChestplate.isChecked())
			manageChest();
			
		// Hand items are only managed while there is something to fight or
		// recover from, so normal play is not disturbed.
		if(target == null && state == State.IDLE && !danger)
			return;
		
		if(autoWindCharge.isChecked())
			updateOffhand();
		if(autoEnderPearl.isChecked())
			updateMainHand();
	}
	
	private void manageChest()
	{
		// Never strip the Elytra mid-glide, and never click faster than
		// allowed.
		if(invCooldown > 0 || MC.player.isFallFlying())
			return;
		
		boolean wearingElytra = chestItem().is(Items.ELYTRA);
		boolean wantElytra = autoElytra.isChecked() && wantsElytra();
		boolean wantChestplate = autoChestplate.isChecked() && !wantElytra
			&& state == State.IDLE && groundTicks >= 3;
		
		if(wantElytra && !wearingElytra)
			swapChest(true);
		else if(wantChestplate && wearingElytra)
			swapChest(false);
	}
	
	private boolean wantsElytra()
	{
		if(inFluid())
			return false;
		if(state != State.IDLE || launchReady())
			return true;
		return airTicks >= 5 && MC.player.fallDistance > 3;
	}
	
	private void swapChest(boolean toElytra)
	{
		int slot = toElytra ? findSlot(MACEElytraHack::isUsableElytra)
			: findBestChestplate();
		
		// Wait for the server to confirm before the next click, even when
		// nothing was found (avoids rescanning the inventory every tick).
		invCooldown = Math.max(actionDelay.getValueI(), slot < 0 ? 10 : 8);
		if(slot < 0)
			return;
		
		if(slot < 9)
		{
			// Hotbar item: one SWAP click instead of three PICKUP clicks.
			IMC.getGameMode().windowClick_SWAP(CHEST_MENU_SLOT, slot);
			return;
		}
		
		int networkSlot = InventoryUtils.toNetworkSlot(slot);
		IMC.getGameMode().windowClick_PICKUP(networkSlot);
		IMC.getGameMode().windowClick_PICKUP(CHEST_MENU_SLOT);
		IMC.getGameMode().windowClick_PICKUP(networkSlot);
	}
	
	private void updateOffhand()
	{
		if(invCooldown > 0 || MC.player.isUsingItem())
			return;
		
		ItemStack offhand = MC.player.getOffhandItem();
		if(offhand.is(Items.WIND_CHARGE))
			return;
		if(safetyMode.isChecked() && offhand.is(Items.TOTEM_OF_UNDYING))
			return;
		
		int slot = findSlot(stack -> stack.is(Items.WIND_CHARGE));
		invCooldown = slot < 0 ? 5 : actionDelay.getValueI();
		if(slot < 0)
			return;
		
		IMC.getGameMode().windowClick_SWAP(InventoryUtils.toNetworkSlot(slot),
			Inventory.SLOT_OFFHAND);
	}
	
	private void updateMainHand()
	{
		if(invCooldown > 0 || striking || MC.player.isUsingItem()
			|| MC.player.getMainHandItem().is(Items.ENDER_PEARL))
			return;
		
		Inventory inventory = MC.player.getInventory();
		
		// Prefer a pearl already in the hotbar: no inventory click needed.
		int hotbar = findHotbar(Items.ENDER_PEARL);
		if(hotbar >= 0)
		{
			inventory.setSelectedSlot(hotbar);
			return;
		}
		
		int slot = findSlot(stack -> stack.is(Items.ENDER_PEARL));
		invCooldown = slot < 0 ? 5 : actionDelay.getValueI();
		if(slot < 9)
			return;
		
		IMC.getGameMode().windowClick_SWAP(InventoryUtils.toNetworkSlot(slot),
			inventory.getSelectedSlot());
	}
	
	// ---------------------------------------------------------------- 5.
	// flight
	
	private void runFlight()
	{
		if(!autoElytra.isChecked() || target == null)
		{
			if(state != State.IDLE)
				endSequence(0);
			return;
		}
		
		switch(state)
		{
			case IDLE -> tryLaunch();
			case LAUNCH -> runLaunch();
			case FLY -> runFly();
		}
	}
	
	/** True when everything needed for a Wind Charge launch is in place. */
	private boolean launchReady()
	{
		return autoElytra.isChecked() && autoWindCharge.isChecked()
			&& target != null && state == State.IDLE && sequenceCooldown == 0
			&& windCooldown == 0 && MC.player.onGround() && !inFluid()
			&& MC.player.getOffhandItem().is(Items.WIND_CHARGE) && engageSafe();
	}
	
	private boolean engageSafe()
	{
		if(!safetyMode.isChecked())
			return true;
		
		if(health() < minHealth.getValue())
			return false;
		
		return isSafeLanding(scanLanding(MC.player.position()))
			&& isSafeLanding(scanLanding(target.position()));
	}
	
	private void tryLaunch()
	{
		if(actionCooldown > 0 || !launchReady())
			return;
		
		// The Elytra is equipped by manageChest() first; launch afterwards.
		if(!chestItem().is(Items.ELYTRA))
			return;
		
		// Looking straight down puts the explosion under the player's feet.
		MC.player.setXRot(90);
		useItem(InteractionHand.OFF_HAND);
		
		windCooldown = WIND_COOLDOWN + actionDelay.getValueI();
		actionCooldown = actionDelay.getValueI();
		state = State.LAUNCH;
		stateTicks = 0;
	}
	
	private void runLaunch()
	{
		if(++stateTicks > LAUNCH_TIMEOUT)
		{
			endSequence(SEQUENCE_COOLDOWN);
			return;
		}
		
		if(MC.player.onGround() || airTicks < 3 || actionCooldown > 0)
			return;
		
		if(MC.player.isFallFlying())
		{
			state = State.FLY;
			stateTicks = 0;
			return;
		}
		
		if(!chestItem().is(Items.ELYTRA))
			return; // still waiting for the swap to be confirmed
			
		startGlide();
		actionCooldown = 4;
	}
	
	/** Same action vanilla performs when you press jump in mid-air. */
	private void startGlide()
	{
		if(MC.player.tryToStartFallFlying())
			MC.player.connection
				.send(new ServerboundPlayerCommandPacket(MC.player,
					ServerboundPlayerCommandPacket.Action.START_FALL_FLYING));
	}
	
	private void runFly()
	{
		if(!MC.player.isFallFlying())
		{
			if(MC.player.onGround() || ++glideLostTicks > 10)
				endSequence(SEQUENCE_COOLDOWN);
			return;
		}
		glideLostTicks = 0;
		
		if(++stateTicks > MAX_FLIGHT_TICKS
			|| safetyMode.isChecked() && health() < minHealth.getValue())
		{
			endSequence(SEQUENCE_COOLDOWN); // give control back to the player
			return;
		}
		
		Vec3 eye = MC.player.getEyePosition();
		Vec3 center = target.getBoundingBox().getCenter();
		double horizontal = Math.hypot(center.x - eye.x, center.z - eye.z);
		double above = eye.y - center.y;
		double distance = eye.distanceTo(center);
		double speed = MC.player.getDeltaMovement().length();
		double reach = effectiveReach();
		
		striking =
			EntityUtils.distanceToHitboxSq(target) <= (reach + 2) * (reach + 2);
		
		if(tryWindBoost(above))
			return;
			
		// Phase 1: climb/cruise to a point above the target.
		// Phase 2: dive straight at the target's hitbox.
		boolean diving = distance <= reach + 2
			|| (above >= 3 && horizontal <= above * 1.5 + 3);
		Vec3 aim = diving ? center
			: target.position().add(0, approachHeight.getValue(), 0);
		
		float wantYaw = yawTo(eye, aim);
		float wantPitch = pitchTo(eye, aim);
		if(!diving)
		{
			wantPitch = Mth.clamp(wantPitch, -35F, 15F);
			if(speed < 0.7) // too slow to climb: nose down to regain speed
				wantPitch = Math.max(wantPitch, 5F);
		}
		
		float step = (float)(MAX_TURN_DEGREES * flightSpeed.getValue());
		float yaw = stepAngle(MC.player.getYRot(), wantYaw, step);
		float pitch = stepAngle(MC.player.getXRot(), wantPitch, step);
		
		// Obstacle and ground avoidance.
		double lookAhead = Math.max(8, speed * 10);
		double ignoreBeyond = diving ? Math.max(distance - 1, 0) : lookAhead;
		if(groundDistance(6) < 3 && distance > reach + 3)
			pitch = Math.min(pitch, -25F);
		if(pathBlocked(yaw, pitch, lookAhead, ignoreBeyond))
		{
			pitch = stepAngle(MC.player.getXRot(), -35F, step * 2);
			if(pathBlocked(yaw, pitch, lookAhead, lookAhead))
			{
				endSequence(SEQUENCE_COOLDOWN);
				return;
			}
		}
		
		MC.player.setYRot(yaw);
		MC.player.setXRot(pitch);
		
		if(striking)
			strike();
	}
	
	/** A Wind Charge only helps when it explodes close to a surface. */
	private boolean tryWindBoost(double above)
	{
		if(!autoWindCharge.isChecked() || windCooldown > 0 || actionCooldown > 0
			|| !MC.player.getOffhandItem().is(Items.WIND_CHARGE)
			|| above >= approachHeight.getValue() - 2
			|| groundDistance(4) > 3.5)
			return false;
		
		MC.player.setXRot(90);
		useItem(InteractionHand.OFF_HAND);
		windCooldown = WIND_COOLDOWN + actionDelay.getValueI();
		actionCooldown = actionDelay.getValueI();
		return true;
	}
	
	private void strike()
	{
		// Prevent pointless attacks: cooldown, LOS and attackability checks.
		if(actionCooldown > 0 || MC.player.getAttackStrengthScale(0.5F) < 0.95F
			|| !EntityUtils.IS_ATTACKABLE_MELEE.test(target)
			|| !BlockUtils.hasLineOfSight(target.getBoundingBox().getCenter()))
			return;
		
		if(EntityUtils.distanceToHitboxSq(target) > effectiveReach()
			* effectiveReach())
			return;
		
		int mace = findHotbar(Items.MACE);
		Inventory inventory = MC.player.getInventory();
		if(mace >= 0 && inventory.getSelectedSlot() != mace)
		{
			inventory.setSelectedSlot(mace);
			actionCooldown = 1; // let the slot change sync first
			return;
		}
		
		MC.gameMode.attack(MC.player, target);
		MC.player.swing(InteractionHand.MAIN_HAND);
		actionCooldown = actionDelay.getValueI();
	}
	
	private double effectiveReach()
	{
		return Math.min(attackDistance.getValue(),
			MC.player.entityInteractionRange());
	}
	
	// ---------------------------------------------------------------- 6.
	// recovery
	
	private boolean detectDanger()
	{
		if(MC.player.onGround() || inFluid() || lastSafePos == null)
			return false;
		
		Vec3 pos = MC.player.position();
		double vy = MC.player.getDeltaMovement().y;
		
		if(pos.y < MC.level.getMinY() + VOID_MARGIN && vy < 0)
			return true;
		
		Landing landing = scanLanding(pos);
		if(landing.kind() == Ground.LAVA)
			return landing.drop() < 24 && vy < -0.3;
		
		if(landing.kind() == Ground.SOLID && !MC.player.isFallFlying())
			return MC.player.fallDistance + landing.drop() - 3 >= health();
		
		return false;
	}
	
	/** Throws one Ender Pearl toward the last safe ground position. */
	private boolean tryRecovery()
	{
		if(!danger || pearlCooldown > 0 || lastSafePos == null)
			return false;
		
		// updateMainHand() puts the pearl in hand; try again next tick.
		if(!MC.player.getMainHandItem().is(Items.ENDER_PEARL))
			return false;
		
		Vec3 eye = MC.player.getEyePosition();
		float yaw = yawTo(eye, lastSafePos);
		float pitch = solvePearlPitch(eye, yaw, lastSafePos);
		if(Float.isNaN(pitch))
			return false; // safe spot out of pearl range
			
		MC.player.setYRot(yaw);
		MC.player.setXRot(pitch);
		useItem(InteractionHand.MAIN_HAND);
		
		pearlCooldown = PEARL_COOLDOWN + actionDelay.getValueI();
		endSequence(SEQUENCE_COOLDOWN);
		return true;
	}
	
	/**
	 * Simulates the pearl's flight (speed 1.5, drag 0.99, gravity 0.03) and
	 * returns the pitch whose landing point is closest to the goal, or NaN.
	 * Block collisions are not simulated, so this is an approximation.
	 */
	private float solvePearlPitch(Vec3 start, float yaw, Vec3 goal)
	{
		Vec3 motion = MC.player.getDeltaMovement();
		double extraY = MC.player.onGround() ? 0 : motion.y;
		float best = Float.NaN;
		double bestError = PEARL_MAX_ERROR;
		
		for(float pitch = -89; pitch <= 89; pitch += 1)
		{
			Vec3 v = Vec3.directionFromRotation(pitch, yaw).scale(1.5)
				.add(motion.x, extraY, motion.z);
			Vec3 p = start;
			
			for(int t = 0; t < 200; t++)
			{
				p = p.add(v);
				v = new Vec3(v.x * 0.99, v.y * 0.99 - 0.03, v.z * 0.99);
				
				if(v.y < 0 && p.y <= goal.y)
				{
					double error = Math.hypot(p.x - goal.x, p.z - goal.z);
					if(error < bestError)
					{
						bestError = error;
						best = pitch;
					}
					break;
				}
			}
		}
		return best;
	}
	
	private void trackSafeGround()
	{
		if(tickCount % 10 != 0 || !MC.player.onGround())
			return;
		
		if(scanLanding(MC.player.position()).kind() == Ground.SOLID)
			lastSafePos = MC.player.position();
	}
	
	// ---------------------------------------------------------------- 7.
	// helpers
	
	private Landing scanLanding(Vec3 from)
	{
		BlockPos.MutableBlockPos pos =
			new BlockPos.MutableBlockPos(from.x, from.y, from.z);
		int minY = MC.level.getMinY();
		
		for(int i = 0; i < SCAN_DEPTH && pos.getY() >= minY; i++)
		{
			BlockState state = MC.level.getBlockState(pos);
			double drop = Math.max(0, from.y - pos.getY() - 1);
			
			if(state.getFluidState().is(FluidTags.LAVA))
				return new Landing(Ground.LAVA, drop);
			if(!state.getFluidState().isEmpty())
				return new Landing(Ground.WATER, drop);
			if(state.blocksMotion())
				return new Landing(Ground.SOLID, drop);
			
			pos.move(0, -1, 0);
		}
		return new Landing(Ground.VOID, SCAN_DEPTH);
	}
	
	private static boolean isSafeLanding(Landing landing)
	{
		return landing.kind() == Ground.SOLID || landing.kind() == Ground.WATER;
	}
	
	private double groundDistance(double max)
	{
		Vec3 from = MC.player.position();
		BlockHitResult hit =
			MC.level.clip(new ClipContext(from, from.add(0, -max, 0),
				ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, MC.player));
		return hit.getType() == HitResult.Type.MISS ? Double.MAX_VALUE
			: from.y - hit.getLocation().y;
	}
	
	/** True if a block sits closer than ignoreBeyond along the look ray. */
	private boolean pathBlocked(float yaw, float pitch, double length,
		double ignoreBeyond)
	{
		Vec3 eye = MC.player.getEyePosition();
		Vec3 end =
			eye.add(Vec3.directionFromRotation(pitch, yaw).scale(length));
		BlockHitResult hit = MC.level.clip(new ClipContext(eye, end,
			ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, MC.player));
		return hit.getType() != HitResult.Type.MISS
			&& eye.distanceTo(hit.getLocation()) < ignoreBeyond;
	}
	
	private void useItem(InteractionHand hand)
	{
		MC.gameMode.useItem(MC.player, hand);
		MC.player.swing(hand);
	}
	
	private ItemStack chestItem()
	{
		return MC.player.getItemBySlot(EquipmentSlot.CHEST);
	}
	
	private boolean inFluid()
	{
		return MC.player.isInWater() || MC.player.isInLava();
	}
	
	private double health()
	{
		return MC.player.getHealth() + MC.player.getAbsorptionAmount();
	}
	
	private static boolean isUsableElytra(ItemStack stack)
	{
		return stack.is(Items.ELYTRA)
			&& stack.getMaxDamage() - stack.getDamageValue() > 1;
	}
	
	private int findSlot(Predicate<ItemStack> filter)
	{
		Inventory inventory = MC.player.getInventory();
		for(int i = 0; i < 36; i++)
			if(filter.test(inventory.getItem(i)))
				return i;
		return -1;
	}
	
	private int findHotbar(Item item)
	{
		Inventory inventory = MC.player.getInventory();
		for(int i = 0; i < 9; i++)
			if(inventory.getItem(i).is(item))
				return i;
		return -1;
	}
	
	private int findBestChestplate()
	{
		for(Item item : CHESTPLATES)
		{
			int slot = findSlot(stack -> stack.is(item));
			if(slot >= 0)
				return slot;
		}
		return -1;
	}
	
	private static float yawTo(Vec3 from, Vec3 to)
	{
		return (float)(Math.toDegrees(Math.atan2(to.z - from.z, to.x - from.x))
			- 90.0);
	}
	
	private static float pitchTo(Vec3 from, Vec3 to)
	{
		double horizontal = Math.hypot(to.x - from.x, to.z - from.z);
		return (float)-Math.toDegrees(Math.atan2(to.y - from.y, horizontal));
	}
	
	private static float stepAngle(float current, float wanted, float maxStep)
	{
		return current
			+ Mth.clamp(Mth.wrapDegrees(wanted - current), -maxStep, maxStep);
	}
	
	// ---------------------------------------------------------------- API
	
	/** For overlays and other hacks; the module never exposes control. */
	public Entity getTarget()
	{
		return target;
	}
	
	public double getAttackDistance()
	{
		return attackDistance.getValue();
	}
}
