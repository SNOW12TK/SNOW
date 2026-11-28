/*
 * Copyright (c) 2014-2026 Wurst-Imperium and contributors.
 *
 * This source code is subject to the terms of the GNU General Public
 * License, version 3. If a copy of the GPL was not distributed with this
 * file, You can obtain one at: https://www.gnu.org/licenses/gpl-3.0.txt
 */
package net.wurstclient.hacks;

import java.util.Comparator;
import java.util.Optional;
import java.util.function.Predicate;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.Holder.Reference;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.wurstclient.Category;
import net.wurstclient.SearchTags;
import net.wurstclient.events.UpdateListener;
import net.wurstclient.hack.Hack;
import net.wurstclient.settings.CheckboxSetting;
import net.wurstclient.settings.EnumSetting;
import net.wurstclient.settings.SliderSetting;
import net.wurstclient.settings.SliderSetting.ValueDisplay;
import net.wurstclient.util.EntityUtils;
import net.wurstclient.util.InventoryUtils;

@SearchTags({"auto mace", "mace", "smash attack", "mace aura", "breach",
	"density"})
public final class AutoMaceHack extends Hack implements UpdateListener
{
	private final SliderSetting reach = new SliderSetting("Reach",
		"How close a target has to be before AutoMace attacks it.", 3, 1, 6,
		0.05, ValueDisplay.DECIMAL.withSuffix(" blocks"));
	
	private final SliderSetting swapRange = new SliderSetting("Swap range",
		"How close a target has to be before AutoMace takes out the mace."
			+ " Swapping early gives the mace time to recharge.",
		6, 2, 12, 0.5, ValueDisplay.DECIMAL.withSuffix(" blocks"));
	
	private final SliderSetting minFall = new SliderSetting("Min fall",
		"How far you have to fall before AutoMace attacks. Smash attacks need"
			+ " more than 1.5 blocks, and more fall means more damage.",
		2, 0, 10, 0.25, ValueDisplay.DECIMAL.withSuffix(" blocks"));
	
	private final EnumSetting<MacePick> macePick = new EnumSetting<>(
		"Mace pick",
		"Smart: Breach against armored targets, Density against the rest.\n"
			+ "Breach: always prefer a Breach mace.\n"
			+ "Density: always prefer a Density mace.\n"
			+ "Any: use whichever mace you have.\n"
			+ "Keep AttributeSwap turned off, or it will fight over the swap.",
		MacePick.values(), MacePick.SMART);
	
	private final SliderSetting armorLimit = new SliderSetting("Breach armor",
		"In Smart mode, targets with at least this much armor are hit with a"
			+ " Breach mace.",
		6, 0, 20, 1, ValueDisplay.INTEGER);
	
	private final CheckboxSetting autoSwap = new CheckboxSetting("Auto-swap",
		"Takes the mace out of your inventory when you are falling towards a"
			+ " target. It never swaps while you are on the ground.",
		true);
	
	private final CheckboxSetting autoAttack =
		new CheckboxSetting("Auto-attack",
			"Attacks for you. If off, AutoMace only swaps and you attack"
				+ " yourself.",
			true);
	
	private final CheckboxSetting waitCooldown = new CheckboxSetting(
		"Wait for cooldown",
		"Only attacks once the mace is fully charged. Turn this off to attack"
			+ " the moment a target is in reach.",
		true);
	
	private final CheckboxSetting targetPlayers =
		new CheckboxSetting("Target players", true);
	
	private final CheckboxSetting targetMobs =
		new CheckboxSetting("Target mobs", false);
	
	private double peakY;
	
	public AutoMaceHack()
	{
		super("AutoMace");
		setCategory(Category.COMBAT);
		addSetting(reach);
		addSetting(swapRange);
		addSetting(minFall);
		addSetting(macePick);
		addSetting(armorLimit);
		addSetting(autoSwap);
		addSetting(autoAttack);
		addSetting(waitCooldown);
		addSetting(targetPlayers);
		addSetting(targetMobs);
	}
	
	@Override
	protected void onEnable()
	{
		peakY = MC.player.getY();
		EVENTS.add(UpdateListener.class, this);
	}
	
	@Override
	protected void onDisable()
	{
		EVENTS.remove(UpdateListener.class, this);
	}
	
	@Override
	public void onUpdate()
	{
		LocalPlayer player = MC.player;
		
		// track how far you have fallen since the highest point
		if(player.onGround() || player.isInWater() || player.isFallFlying()
			|| player.getAbilities().flying)
		{
			peakY = player.getY();
			return;
		}
		peakY = Math.max(peakY, player.getY());
		double fallen = peakY - player.getY();
		
		// only act while falling down, not while still flying upwards
		if(player.getDeltaMovement().y >= 0)
			return;
		
		Entity target = findTarget(swapRange.getValue());
		if(target == null)
			return;
		
		if(autoSwap.isChecked())
			selectMace(target);
		
		if(!autoAttack.isChecked() || !player.getMainHandItem().is(Items.MACE))
			return;
		
		if(fallen < minFall.getValue())
			return;
		
		if(EntityUtils.distanceToHitboxSq(target) > reach.getValueSq())
			return;
		
		if(waitCooldown.isChecked() && player.getAttackStrengthScale(0) < 0.95F)
			return;
		
		MC.gameMode.attack(player, target);
		player.swing(InteractionHand.MAIN_HAND);
	}
	
	private Entity findTarget(double range)
	{
		double rangeSq = Mth.square(range);
		
		return EntityUtils.getMeleeAttackableEntities()
			.filter(e -> EntityUtils.distanceToHitboxSq(e) <= rangeSq)
			.filter(this::isWantedTarget)
			.min(Comparator
				.<Entity> comparingDouble(EntityUtils::distanceToHitboxSq))
			.orElse(null);
	}
	
	private boolean isWantedTarget(Entity e)
	{
		if(e instanceof Player)
			return targetPlayers.isChecked();
		
		return e instanceof LivingEntity && targetMobs.isChecked();
	}
	
	private void selectMace(Entity target)
	{
		LocalPlayer player = MC.player;
		
		boolean armored = target instanceof LivingEntity living
			&& living.getArmorValue() >= armorLimit.getValueI();
		
		Predicate<ItemStack> preferred = switch(macePick.getSelected())
		{
			case BREACH -> stack -> hasEnchantment(stack, Enchantments.BREACH);
			case DENSITY -> stack -> hasEnchantment(stack,
				Enchantments.DENSITY);
			case SMART -> armored
				? stack -> hasEnchantment(stack, Enchantments.BREACH)
				: stack -> hasEnchantment(stack, Enchantments.DENSITY);
			case ANY -> stack -> stack.is(Items.MACE);
		};
		
		// already holding the mace we want
		if(preferred.test(player.getMainHandItem()))
			return;
		
		// take the preferred mace if you have one
		if(InventoryUtils.selectItem(preferred, 36))
			return;
		
		// otherwise any mace is better than nothing
		if(!player.getMainHandItem().is(Items.MACE))
			InventoryUtils.selectItem(Items.MACE, 36);
	}
	
	private boolean hasEnchantment(ItemStack stack,
		ResourceKey<Enchantment> enchantment)
	{
		if(!stack.is(Items.MACE))
			return false;
		
		RegistryAccess drm = MC.level.registryAccess();
		Registry<Enchantment> registry =
			drm.lookupOrThrow(Registries.ENCHANTMENT);
		
		Optional<Reference<Enchantment>> entry = registry.get(enchantment);
		return entry
			.map(e -> EnchantmentHelper.getItemEnchantmentLevel(e, stack))
			.orElse(0) > 0;
	}
	
	private enum MacePick
	{
		SMART("Smart"),
		BREACH("Breach"),
		DENSITY("Density"),
		ANY("Any");
		
		private final String name;
		
		private MacePick(String name)
		{
			this.name = name;
		}
		
		@Override
		public String toString()
		{
			return name;
		}
	}
}
