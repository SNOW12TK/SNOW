/*
 * Copyright (c) 2014-2026 Wurst-Imperium and contributors.
 *
 * This source code is subject to the terms of the GNU General Public
 * License, version 3. If a copy of the GPL was not distributed with this
 * file, You can obtain one at: https://www.gnu.org/licenses/gpl-3.0.txt
 */
package net.wurstclient.hacks;

import net.minecraft.world.item.Items;
import net.wurstclient.Category;
import net.wurstclient.SearchTags;
import net.wurstclient.events.UpdateListener;
import net.wurstclient.hack.Hack;
import net.wurstclient.settings.CheckboxSetting;
import net.wurstclient.util.ChatUtils;
import net.wurstclient.util.InventoryUtils;
import net.wurstclient.util.Rotation;

@SearchTags({"auto wind charge", "wind charge", "wind burst", "mace combo",
	"mace"})
public final class AutoWindChargeHack extends Hack implements UpdateListener
{
	private final CheckboxSetting aimDown = new CheckboxSetting("Aim down",
		"Looks straight down while throwing the wind charge, so that it"
			+ " launches you upwards.",
		true);
	
	private final CheckboxSetting autoJump = new CheckboxSetting("Auto jump",
		"Jumps for you when the hack is activated. If you prefer to jump"
			+ " yourself, leave this off.",
		false);
	
	private enum Stage
	{
		SELECT_CHARGE,
		WAIT_FOR_FALL,
		SELECT_MACE
	}
	
	private Stage stage;
	private int timeout;
	
	public AutoWindChargeHack()
	{
		super("AutoWindCharge");
		setCategory(Category.COMBAT);
		addSetting(aimDown);
		addSetting(autoJump);
	}
	
	@Override
	protected void onEnable()
	{
		stage = Stage.SELECT_CHARGE;
		timeout = 0;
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
		switch(stage)
		{
			case SELECT_CHARGE -> selectCharge();
			case WAIT_FOR_FALL -> waitForFall();
			case SELECT_MACE -> selectMace();
		}
	}
	
	private void selectCharge()
	{
		// already holding a wind charge: use it
		if(MC.player.getMainHandItem().is(Items.WIND_CHARGE))
		{
			throwCharge();
			return;
		}
		
		// look for a wind charge in the whole inventory and move it to the
		// selected slot
		if(timeout++ > 20 || !InventoryUtils.selectItem(Items.WIND_CHARGE))
		{
			ChatUtils.error("No wind charge found in your inventory.");
			setEnabled(false);
		}
	}
	
	private void throwCharge()
	{
		if(aimDown.isChecked())
			new Rotation(MC.player.getYRot(), 90).sendPlayerLookPacket();
		
		IMC.getGameMode().rightClickItem();
		
		if(aimDown.isChecked())
			new Rotation(MC.player.getYRot(), MC.player.getXRot())
				.sendPlayerLookPacket();
		
		if(autoJump.isChecked() && MC.player.onGround())
			MC.player.jumpFromGround();
		
		stage = Stage.WAIT_FOR_FALL;
		timeout = 0;
	}
	
	private void waitForFall()
	{
		// launched up and now falling down again
		if(!MC.player.onGround() && MC.player.getDeltaMovement().y < -0.2)
		{
			stage = Stage.SELECT_MACE;
			timeout = 0;
			selectMace();
			return;
		}
		
		// never launched: give up after 5 seconds
		if(timeout++ > 100)
			setEnabled(false);
	}
	
	private void selectMace()
	{
		// the mace is in your hand: done. The hack turns itself off and will
		// not switch items again until you activate it the next time.
		if(MC.player.getMainHandItem().is(Items.MACE))
		{
			setEnabled(false);
			return;
		}
		
		if(timeout++ > 20 || !InventoryUtils.selectItem(Items.MACE))
		{
			ChatUtils.error("No mace found in your inventory.");
			setEnabled(false);
		}
	}
}
