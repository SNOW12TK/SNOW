/*
 * Copyright (c) 2014-2026 Wurst-Imperium and contributors.
 *
 * This source code is subject to the terms of the GNU General Public
 * License, version 3. If a copy of the GPL was not distributed with this
 * file, You can obtain one at: https://www.gnu.org/licenses/gpl-3.0.txt
 */
package net.wurstclient.hacks;

import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Items;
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
 * MACEElytra automates equipment preparation and target selection for
 * Elytra/Mace combat. It deliberately does not perform attacks or send
 * movement/rotation packets: the player remains in control of the attack.
 */
@SearchTags({"mace elytra", "MACEElytra", "elytra combat"})
public final class MACEElytraHack extends Hack implements UpdateListener
{
	private final CheckboxSetting autoElytra =
		new CheckboxSetting("Auto Elytra",
			"Equip an Elytra when airborne and preparing to glide.", true);
	
	private final CheckboxSetting autoChestplate = new CheckboxSetting(
		"Auto Chestplate", "Restore a chestplate after landing.", true);
	
	private final CheckboxSetting autoWindCharge =
		new CheckboxSetting("Auto Wind Charge",
			"Keep a Wind Charge in the offhand when available.", true);
	
	private final CheckboxSetting autoEnderPearl =
		new CheckboxSetting("Auto Ender Pearl",
			"Select an Ender Pearl in the main hand when available.", true);
	
	private final CheckboxSetting autoTarget = new CheckboxSetting(
		"Auto Target",
		"Select the nearest visible attackable player. Does not attack.", true);
	
	private final SliderSetting attackDistance = new SliderSetting(
		"Attack Distance", "Preferred distance for manual attack timing.", 3.5,
		1, 6, 0.5, ValueDisplay.DECIMAL);
	
	private final SliderSetting targetRange = new SliderSetting("Target Range",
		"Maximum distance for selecting a player target.", 32, 4, 64, 1,
		ValueDisplay.INTEGER);
	
	private final CheckboxSetting safetyMode = new CheckboxSetting(
		"Safety Mode",
		"Avoid inventory actions while a container is open and do not swap armor while gliding.",
		true);
	
	private Entity target;
	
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
		addSetting(targetRange);
		addSetting(safetyMode);
	}
	
	@Override
	protected void onEnable()
	{
		target = null;
		EVENTS.add(UpdateListener.class, this);
	}
	
	@Override
	protected void onDisable()
	{
		EVENTS.remove(UpdateListener.class, this);
		target = null;
	}
	
	@Override
	public void onUpdate()
	{
		if(MC.player == null || MC.level == null || MC.gameMode == null)
			return;
		
		if(autoTarget.isChecked())
			updateTarget();
		else
			target = null;
		
		if(safetyMode.isChecked()
			&& MC.gui.screen() instanceof AbstractContainerScreen)
			return;
		
		if(autoElytra.isChecked() || autoChestplate.isChecked())
			updateChestEquipment();
		
		if(autoWindCharge.isChecked())
			updateOffhand();
		
		if(autoEnderPearl.isChecked())
			updateMainHand();
	}
	
	private void updateTarget()
	{
		double rangeSq = targetRange.getValue() * targetRange.getValue();
		target = EntityUtils.getMeleeAttackableEntities()
			.filter(entity -> entity instanceof Player)
			.filter(entity -> entity != MC.player)
			.filter(EntityUtils.IS_ATTACKABLE_MELEE)
			.filter(entity -> EntityUtils.distanceToHitboxSq(entity) <= rangeSq)
			.filter(entity -> BlockUtils
				.hasLineOfSight(entity.getBoundingBox().getCenter()))
			.min((a, b) -> Double.compare(EntityUtils.distanceToHitboxSq(a),
				EntityUtils.distanceToHitboxSq(b)))
			.orElse(null);
	}
	
	private void updateChestEquipment()
	{
		if(MC.player.isFallFlying())
			return;
		
		boolean airborne = !MC.player.onGround();
		boolean shouldUseElytra = airborne && autoElytra.isChecked();
		boolean shouldRestoreChestplate =
			MC.player.onGround() && autoChestplate.isChecked();
		
		if(shouldUseElytra
			&& !MC.player.getItemBySlot(EquipmentSlot.CHEST).is(Items.ELYTRA))
			swapChestItem(Items.ELYTRA);
		else if(shouldRestoreChestplate
			&& MC.player.getItemBySlot(EquipmentSlot.CHEST).is(Items.ELYTRA))
			swapChestItem(null);
	}
	
	/** Pass null to restore the first chestplate found in the inventory. */
	private void swapChestItem(net.minecraft.world.item.Item wantedItem)
	{
		Inventory inventory = MC.player.getInventory();
		int sourceSlot =
			findInventorySlot(stack -> wantedItem == null
				? stack.is(Items.NETHERITE_CHESTPLATE)
					|| stack.is(Items.DIAMOND_CHESTPLATE)
					|| stack.is(Items.IRON_CHESTPLATE)
					|| stack.is(Items.GOLDEN_CHESTPLATE)
					|| stack.is(Items.CHAINMAIL_CHESTPLATE)
					|| stack.is(Items.LEATHER_CHESTPLATE)
				: stack.is(wantedItem));
		
		if(sourceSlot < 0)
			return;
			
		// Use three PICKUP clicks to swap the inventory item with the chest
		// armor slot (menu slot 6), returning the old armor to its source slot.
		int networkSlot = InventoryUtils.toNetworkSlot(sourceSlot);
		IMC.getGameMode().windowClick_PICKUP(networkSlot);
		IMC.getGameMode().windowClick_PICKUP(6);
		IMC.getGameMode().windowClick_PICKUP(networkSlot);
	}
	
	private void updateOffhand()
	{
		if(MC.player.getOffhandItem().is(Items.WIND_CHARGE))
			return;
		
		int slot = findInventorySlot(stack -> stack.is(Items.WIND_CHARGE));
		if(slot < 0)
			return;
		
		// SWAP uses the inventory index for the offhand button (40).
		IMC.getGameMode().windowClick_SWAP(InventoryUtils.toNetworkSlot(slot),
			Inventory.SLOT_OFFHAND);
	}
	
	private void updateMainHand()
	{
		Inventory inventory = MC.player.getInventory();
		if(MC.player.getMainHandItem().is(Items.ENDER_PEARL))
			return;
		
		// Prefer a pearl already in the hotbar to avoid inventory clicks.
		for(int i = 0; i < 9; i++)
			if(inventory.getItem(i).is(Items.ENDER_PEARL))
			{
				inventory.setSelectedSlot(i);
				return;
			}
		
		int sourceSlot =
			findInventorySlot(stack -> stack.is(Items.ENDER_PEARL));
		if(sourceSlot < 9 || sourceSlot >= 36)
			return;
		
		int selectedSlot = inventory.getSelectedSlot();
		IMC.getGameMode().windowClick_SWAP(
			InventoryUtils.toNetworkSlot(sourceSlot), selectedSlot);
	}
	
	private int findInventorySlot(
		java.util.function.Predicate<net.minecraft.world.item.ItemStack> filter)
	{
		Inventory inventory = MC.player.getInventory();
		for(int i = 0; i < 36; i++)
			if(filter.test(inventory.getItem(i)))
				return i;
		return -1;
	}
	
	/** Exposed for future GUI/overlay integration; no attack is ever issued. */
	public Entity getTarget()
	{
		return target;
	}
	
	/** Preferred manual attack distance, in blocks. */
	public double getAttackDistance()
	{
		return attackDistance.getValue();
	}
}
