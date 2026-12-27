package com.viewcustommenuswaps;

import com.google.gson.Gson;
import com.google.gson.JsonSyntaxException;
import com.google.gson.reflect.TypeToken;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import javax.inject.Inject;
import javax.inject.Singleton;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.EntityOps;
import net.runelite.api.ItemComposition;
import net.runelite.api.NPCComposition;
import net.runelite.api.ObjectComposition;
import net.runelite.api.ParamID;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.widgets.Widget;
import net.runelite.api.widgets.WidgetUtil;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.game.ItemManager;
import net.runelite.client.game.ItemVariationMapping;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginManager;
import net.runelite.client.util.Text;

/**
 * Collects right-click menu swaps and hides directly from active plugins' saved configurations.
 * Supports Menu Entry Swapper (items, worn items, objects, NPCs, UI, and built-in swaps/hides),
 * Custom Menu Swaps, Region Menu Swaps, Drop Lists, and Ground Items.
 */
@Slf4j
@Singleton
class ConfigMenuChangeCollector
{
	static final String PLUGIN_MES = "Menu Entry Swapper";
	static final String PLUGIN_CUSTOM_MENU_SWAPS = "Custom Menu Swaps";
	static final String PLUGIN_REGION_MENU_SWAPS = "Region Menu Swaps";
	static final String PLUGIN_DROP_LISTS = "Drop Lists";
	static final String PLUGIN_GROUND_ITEMS = "Ground Items";
	static final String PLUGIN_OTHER = "Other plugins";

	static final String GROUP_MES = "menuentryswapper";
	static final String GROUP_SHIFTCLICK = "shiftclick";
	static final String GROUP_CUSTOM_MENU_SWAPS = "hotkeyablemenuswaps";
	static final String GROUP_REGION_MENU_SWAPS = "regionmenuswaps";
	static final String GROUP_DROP_LISTS = "drop-lists";
	static final String GROUP_GROUND_ITEMS = "grounditems";

	private static final String USE = "Use";
	private static final String REMOVE = "Remove";
	private static final String WALK_HERE = "Walk here";
	private static final String DROP = "Drop";
	private static final int MAX_HOTKEY_SWAPS = 40;

	private static final Set<String> TRACKED_GROUPS = Set.of(
		GROUP_MES,
		GROUP_SHIFTCLICK,
		GROUP_CUSTOM_MENU_SWAPS,
		GROUP_REGION_MENU_SWAPS,
		GROUP_DROP_LISTS,
		GROUP_GROUND_ITEMS
	);

	@Data
	private static class DropListRecord
	{
		private String name;
		private List<Integer> itemIds;
		private boolean enabled;
	}

	@Data
	private static class RegionProfileRecord
	{
		private String name;
		private boolean global;
		private List<Integer> regions;
		private String swaps;
		private String shiftSwaps;
		private String hides;
		private boolean enabled;
	}

	static final class CompiledRule
	{
		private final Pattern optionPattern;
		private final Pattern targetPattern;
		private final boolean hide;

		CompiledRule(String optionSpec, String targetSpec, boolean hide)
		{
			this.optionPattern = compileWildcard(optionSpec);
			this.targetPattern = compileWildcard(targetSpec);
			this.hide = hide;
		}

		boolean matches(String option, String target, boolean isHide)
		{
			if (this.hide != isHide)
			{
				return false;
			}
			if (optionPattern != null && !optionPattern.matcher(option.toLowerCase(Locale.ROOT)).matches())
			{
				return false;
			}
			if (targetPattern != null && !targetPattern.matcher(target.toLowerCase(Locale.ROOT)).matches())
			{
				return false;
			}
			return true;
		}

		private static Pattern compileWildcard(String raw)
		{
			if (raw == null)
			{
				return null;
			}
			String trimmed = raw.trim().toLowerCase(Locale.ROOT);
			if (trimmed.isEmpty() || trimmed.matches("\\*+"))
			{
				return null;
			}
			StringBuilder regex = new StringBuilder();
			int start = 0;
			int star = trimmed.indexOf('*');
			while (star != -1)
			{
				if (star > start)
				{
					regex.append(Pattern.quote(trimmed.substring(start, star)));
				}
				regex.append(".*");
				start = star + 1;
				star = trimmed.indexOf('*', start);
			}
			if (start < trimmed.length())
			{
				regex.append(Pattern.quote(trimmed.substring(start)));
			}
			return Pattern.compile(regex.toString());
		}
	}

	static final class Snapshot
	{
		final List<MenuChange> changes;
		final Set<Integer> dropListItemIds;
		final List<CompiledRule> textRules;
		final boolean mesActive;
		final boolean mesLeftClickEnabled;
		final boolean mesShiftClickEnabled;
		final boolean mesObjectEnabled;
		final boolean mesNpcEnabled;
		final boolean mesObjectShiftWalkHere;
		final boolean mesNpcShiftWalkHere;
		final boolean mesGroundItemShiftWalkHere;
		final boolean mesRemoveDeadNpcs;
		final boolean groundItemsDeprioritizeHidden;

		Snapshot(
			List<MenuChange> changes,
			Set<Integer> dropListItemIds,
			List<CompiledRule> textRules,
			boolean mesActive,
			boolean mesLeftClickEnabled,
			boolean mesShiftClickEnabled,
			boolean mesObjectEnabled,
			boolean mesNpcEnabled,
			boolean mesObjectShiftWalkHere,
			boolean mesNpcShiftWalkHere,
			boolean mesGroundItemShiftWalkHere,
			boolean mesRemoveDeadNpcs,
			boolean groundItemsDeprioritizeHidden)
		{
			this.changes = changes;
			this.dropListItemIds = dropListItemIds;
			this.textRules = textRules;
			this.mesActive = mesActive;
			this.mesLeftClickEnabled = mesLeftClickEnabled;
			this.mesShiftClickEnabled = mesShiftClickEnabled;
			this.mesObjectEnabled = mesObjectEnabled;
			this.mesNpcEnabled = mesNpcEnabled;
			this.mesObjectShiftWalkHere = mesObjectShiftWalkHere;
			this.mesNpcShiftWalkHere = mesNpcShiftWalkHere;
			this.mesGroundItemShiftWalkHere = mesGroundItemShiftWalkHere;
			this.mesRemoveDeadNpcs = mesRemoveDeadNpcs;
			this.groundItemsDeprioritizeHidden = groundItemsDeprioritizeHidden;
		}
	}

	@Inject
	private Client client;

	@Inject
	private ConfigManager configManager;

	@Inject
	private ItemManager itemManager;

	@Inject
	private PluginManager pluginManager;

	@Inject
	private Gson gson;

	// Option names of configured UI swaps, observed while interfaces are open. Keyed by swap config suffix and op.
	private final Map<String, String> observedWidgetOps = new HashMap<>();

	static boolean isTrackedConfigGroup(String group)
	{
		return group != null && TRACKED_GROUPS.contains(group);
	}

	/**
	 * Remembers the option name of a widget op that a saved Menu Entry Swapper UI swap points to.
	 *
	 * @return whether this taught us a new name, meaning collected changes are out of date
	 */
	boolean recordWidgetOp(int componentId, int itemId, int opId, String option)
	{
		String suffix = uiSwapSuffix(componentId, itemId);
		String op = String.valueOf(opId);
		if (!op.equals(configManager.getConfiguration(GROUP_MES, "ui_" + suffix))
			&& !op.equals(configManager.getConfiguration(GROUP_MES, "ui_shift_" + suffix)))
		{
			return false;
		}
		return !option.equals(observedWidgetOps.put(suffix + ":" + op, option));
	}

	private static String uiSwapSuffix(int componentId, int itemId)
	{
		return itemId >= 0 ? componentId + "_" + ItemVariationMapping.map(itemId) : String.valueOf(componentId);
	}

	void clearWidgetOps()
	{
		observedWidgetOps.clear();
	}

	/**
	 * Collects all configured menu swaps and hides from active plugins. Must be called on the client thread.
	 */
	Snapshot collect()
	{
		List<MenuChange> changes = new ArrayList<>();
		Set<Integer> dropListItemIds = new HashSet<>();
		List<CompiledRule> textRules = new ArrayList<>();

		boolean mesActive = isPluginActive(PLUGIN_MES);
		boolean mesLeftClick = mesActive && getBoolConfig(GROUP_MES, "leftClickCustomization", true);
		boolean mesShiftClick = mesActive && getBoolConfig(GROUP_MES, "shiftClickCustomization", true);
		boolean mesObject = mesActive && getBoolConfig(GROUP_MES, "objectCustomization", true);
		boolean mesNpc = mesActive && getBoolConfig(GROUP_MES, "npcCustomization", true);
		boolean mesObjectShiftWalkHere = mesActive && getBoolConfig(GROUP_MES, "objectShiftClickWalkHere", false);
		boolean mesNpcShiftWalkHere = mesActive && getBoolConfig(GROUP_MES, "npcShiftClickWalkHere", false);
		boolean mesGroundShiftWalkHere = mesActive && getBoolConfig(GROUP_MES, "groundItemShiftClickWalkHere", false);
		boolean mesRemoveDeadNpcs = mesActive && getBoolConfig(GROUP_MES, "removeDeadNpcMenus", false);

		if (mesActive)
		{
			if (mesLeftClick)
			{
				collectMesInventoryItems(changes, GROUP_MES, "item_", MenuChange.ChangeType.LEFT_CLICK_SWAP);
				collectMesWornItems(changes, "wornitem_", "wornitem_shift_", MenuChange.ChangeType.LEFT_CLICK_SWAP);
				collectMesUiSwaps(changes, "ui_", "ui_shift_", MenuChange.ChangeType.LEFT_CLICK_SWAP);
			}
			if (mesShiftClick)
			{
				collectMesInventoryItems(changes, GROUP_SHIFTCLICK, "item_", MenuChange.ChangeType.SHIFT_CLICK_SWAP);
				collectMesWornItems(changes, "wornitem_shift_", null, MenuChange.ChangeType.SHIFT_CLICK_SWAP);
				collectMesUiSwaps(changes, "ui_shift_", null, MenuChange.ChangeType.SHIFT_CLICK_SWAP);
			}
			if (mesObject)
			{
				collectMesObjects(changes, "object_", "object_shift_", MenuChange.ChangeType.LEFT_CLICK_SWAP);
				collectMesObjects(changes, "object_shift_", null, MenuChange.ChangeType.SHIFT_CLICK_SWAP);
			}
			if (mesNpc)
			{
				collectMesNpcs(changes, "npc_", "npc_shift_", MenuChange.ChangeType.LEFT_CLICK_SWAP);
				collectMesNpcs(changes, "npc_shift_", null, MenuChange.ChangeType.SHIFT_CLICK_SWAP);
			}
			collectMesBuiltInSwaps(changes, textRules);
		}

		if (isPluginActive(PLUGIN_CUSTOM_MENU_SWAPS))
		{
			collectCustomMenuSwaps(changes, textRules);
		}

		if (isPluginActive(PLUGIN_REGION_MENU_SWAPS))
		{
			collectRegionMenuSwaps(changes, textRules);
		}

		if (isPluginActive(PLUGIN_DROP_LISTS))
		{
			collectDropLists(changes, dropListItemIds);
		}

		boolean groundDeprioritize = false;
		if (isPluginActive(PLUGIN_GROUND_ITEMS))
		{
			groundDeprioritize = collectGroundItems(changes, textRules);
		}

		return new Snapshot(
			changes,
			dropListItemIds,
			textRules,
			mesActive,
			mesLeftClick,
			mesShiftClick,
			mesObject,
			mesNpc,
			mesObjectShiftWalkHere,
			mesNpcShiftWalkHere,
			mesGroundShiftWalkHere,
			mesRemoveDeadNpcs,
			groundDeprioritize
		);
	}

	String getMesInventorySwapOption(int itemId, boolean shift)
	{
		String group = shift ? GROUP_SHIFTCLICK : GROUP_MES;
		String cfg = configManager.getConfiguration(group, "item_" + ItemVariationMapping.map(itemId));
		if (cfg == null || cfg.isEmpty())
		{
			return null;
		}
		ItemComposition item = itemManager.getItemComposition(itemId);
		return item != null ? resolveInventoryItemOption(item, cfg) : null;
	}

	String getMesWornItemSwapOption(int itemId, boolean shift)
	{
		String key = (shift ? "wornitem_shift_" : "wornitem_") + ItemVariationMapping.map(itemId);
		String cfg = configManager.getConfiguration(GROUP_MES, key);
		if (cfg == null || cfg.isEmpty())
		{
			return null;
		}
		ItemComposition item = itemManager.getItemComposition(itemId);
		return item != null ? resolveWornItemOption(item, cfg) : null;
	}

	String getMesObjectSwapOption(int objectId, boolean shift)
	{
		String key = (shift ? "object_shift_" : "object_") + objectId;
		String cfg = configManager.getConfiguration(GROUP_MES, key);
		if (cfg == null || cfg.isEmpty())
		{
			return null;
		}
		ObjectComposition obj = client.getObjectDefinition(objectId);
		return obj != null ? resolveObjectOption(obj, cfg) : null;
	}

	String getMesNpcSwapOption(int npcId, boolean shift)
	{
		String key = (shift ? "npc_shift_" : "npc_") + npcId;
		String cfg = configManager.getConfiguration(GROUP_MES, key);
		if (cfg == null || cfg.isEmpty())
		{
			return null;
		}
		NPCComposition npc = client.getNpcDefinition(npcId);
		return npc != null ? resolveNpcOption(npc, cfg) : null;
	}

	boolean hasMesUiSwap(int componentId, int itemId, boolean shift)
	{
		String key = (shift ? "ui_shift_" : "ui_") + uiSwapSuffix(componentId, itemId);
		String cfg = configManager.getConfiguration(GROUP_MES, key);
		return cfg != null && !cfg.isEmpty();
	}

	static String getOriginalInventoryOption(ItemComposition item, boolean shift)
	{
		String[] actions = item.getInventoryActions();
		if (shift)
		{
			int shiftIdx = item.getShiftClickActionIndex();
			if (actions != null && shiftIdx >= 0 && shiftIdx < actions.length
				&& actions[shiftIdx] != null && !actions[shiftIdx].isEmpty())
			{
				return actions[shiftIdx];
			}
		}
		if (actions != null)
		{
			int limit = Math.min(3, actions.length);
			for (int i = 0; i < limit; i++)
			{
				String action = actions[i];
				if (action != null && !action.isEmpty())
				{
					return action;
				}
			}
		}
		return USE;
	}

	private void collectMesInventoryItems(
		List<MenuChange> out,
		String group,
		String keyPrefix,
		MenuChange.ChangeType changeType)
	{
		String fullPrefix = group + "." + keyPrefix;
		List<String> keys = getKeys(fullPrefix);
		boolean shift = changeType == MenuChange.ChangeType.SHIFT_CLICK_SWAP;
		for (String key : keys)
		{
			int itemId = parseIntOrMinusOne(key.substring(fullPrefix.length()));
			if (itemId < 0)
			{
				continue;
			}
			String cfg = configManager.getConfiguration(group, keyPrefix + itemId);
			if (cfg == null || cfg.isEmpty())
			{
				continue;
			}
			ItemComposition item = itemManager.getItemComposition(itemId);
			if (item == null)
			{
				continue;
			}
			String option = resolveInventoryItemOption(item, cfg);
			if (option != null && !option.isEmpty())
			{
				String name = safeItemName(item);
				String original = getOriginalInventoryOption(item, shift);
				out.add(new MenuChange(
					PLUGIN_MES,
					changeType,
					MenuChange.TargetKind.ITEM,
					item.getId(),
					name,
					original,
					option,
					null
				));
			}
		}
	}

	private void collectMesWornItems(
		List<MenuChange> out,
		String keyPrefix,
		String excludePrefix,
		MenuChange.ChangeType changeType)
	{
		String fullPrefix = GROUP_MES + "." + keyPrefix;
		String fullExclude = excludePrefix != null ? GROUP_MES + "." + excludePrefix : null;
		for (String key : getKeys(fullPrefix))
		{
			if (fullExclude != null && key.startsWith(fullExclude))
			{
				continue;
			}
			int itemId = parseIntOrMinusOne(key.substring(fullPrefix.length()));
			if (itemId < 0)
			{
				continue;
			}
			String cfg = configManager.getConfiguration(GROUP_MES, keyPrefix + itemId);
			if (cfg == null || cfg.isEmpty())
			{
				continue;
			}
			ItemComposition item = itemManager.getItemComposition(itemId);
			if (item == null)
			{
				continue;
			}
			String option = resolveWornItemOption(item, cfg);
			if (option != null && !option.isEmpty())
			{
				out.add(new MenuChange(
					PLUGIN_MES,
					changeType,
					MenuChange.TargetKind.WORN_ITEM,
					item.getId(),
					safeItemName(item),
					REMOVE,
					option,
					null
				));
			}
		}
	}

	private void collectMesObjects(
		List<MenuChange> out,
		String keyPrefix,
		String excludePrefix,
		MenuChange.ChangeType changeType)
	{
		String fullPrefix = GROUP_MES + "." + keyPrefix;
		String fullExclude = excludePrefix != null ? GROUP_MES + "." + excludePrefix : null;
		for (String key : getKeys(fullPrefix))
		{
			if (fullExclude != null && key.startsWith(fullExclude))
			{
				continue;
			}
			int objectId = parseIntOrMinusOne(key.substring(fullPrefix.length()));
			if (objectId < 0)
			{
				continue;
			}
			String cfg = configManager.getConfiguration(GROUP_MES, keyPrefix + objectId);
			if (cfg == null || cfg.isEmpty())
			{
				continue;
			}
			ObjectComposition obj = client.getObjectDefinition(objectId);
			if (obj == null)
			{
				continue;
			}
			String option = resolveObjectOption(obj, cfg);
			if (option == null || option.isEmpty())
			{
				continue;
			}
			String name = cleanName(obj.getName(), "Object #" + objectId);
			String original = firstAction(obj.getActions());
			out.add(new MenuChange(
				PLUGIN_MES,
				changeType,
				MenuChange.TargetKind.OBJECT,
				-1,
				name,
				original,
				option,
				null
			));
		}
	}

	private void collectMesNpcs(
		List<MenuChange> out,
		String keyPrefix,
		String excludePrefix,
		MenuChange.ChangeType changeType)
	{
		String fullPrefix = GROUP_MES + "." + keyPrefix;
		String fullExclude = excludePrefix != null ? GROUP_MES + "." + excludePrefix : null;
		for (String key : getKeys(fullPrefix))
		{
			if (fullExclude != null && key.startsWith(fullExclude))
			{
				continue;
			}
			int npcId = parseIntOrMinusOne(key.substring(fullPrefix.length()));
			if (npcId < 0)
			{
				continue;
			}
			String cfg = configManager.getConfiguration(GROUP_MES, keyPrefix + npcId);
			if (cfg == null || cfg.isEmpty())
			{
				continue;
			}
			NPCComposition npc = client.getNpcDefinition(npcId);
			if (npc == null)
			{
				continue;
			}
			String option = resolveNpcOption(npc, cfg);
			if (option == null || option.isEmpty())
			{
				continue;
			}
			String name = cleanName(npc.getName(), "NPC #" + npcId);
			String original = firstAction(npc.getActions());
			out.add(new MenuChange(
				PLUGIN_MES,
				changeType,
				MenuChange.TargetKind.NPC,
				-1,
				name,
				original,
				option,
				null
			));
		}
	}

	private void collectMesUiSwaps(
		List<MenuChange> out,
		String keyPrefix,
		String excludePrefix,
		MenuChange.ChangeType changeType)
	{
		String fullPrefix = GROUP_MES + "." + keyPrefix;
		String fullExclude = excludePrefix != null ? GROUP_MES + "." + excludePrefix : null;
		for (String key : getKeys(fullPrefix))
		{
			if (fullExclude != null && key.startsWith(fullExclude))
			{
				continue;
			}
			String suffix = key.substring(fullPrefix.length());
			String[] parts = suffix.split("_");
			if (parts.length == 0 || parts.length > 2)
			{
				continue;
			}
			int componentId = parseIntOrMinusOne(parts[0]);
			int subId = parts.length == 2 ? parseIntOrMinusOne(parts[1]) : -1;
			if (componentId < 0)
			{
				continue;
			}
			String cfg = configManager.getConfiguration(GROUP_MES, keyPrefix + suffix);
			if (cfg == null || cfg.isEmpty())
			{
				continue;
			}
			int opId = parseIntOrMinusOne(cfg);
			if (opId < 0)
			{
				continue;
			}

			int interfaceId = WidgetUtil.componentToInterface(componentId);
			String interfaceName = describeInterface(interfaceId);

			int itemId = -1;
			String target;
			if (subId >= 0)
			{
				ItemComposition item = itemManager.getItemComposition(subId);
				if (item != null)
				{
					itemId = item.getId();
					target = safeItemName(item);
				}
				else
				{
					target = interfaceName + " #" + subId;
				}
			}
			else
			{
				target = resolveWidgetTargetName(componentId, interfaceName);
			}

			String option = resolveWidgetOp(componentId, suffix, opId);
			out.add(new MenuChange(
				PLUGIN_MES,
				changeType,
				MenuChange.TargetKind.UI,
				itemId,
				target,
				null,
				option,
				interfaceName
			));
		}
	}

	private void collectMesBuiltInSwaps(List<MenuChange> out, List<CompiledRule> textRules)
	{
		// Hides / Walk-here overrides (off by default)
		if (getBoolConfig(GROUP_MES, "removeDeadNpcMenus", false))
		{
			out.add(new MenuChange(PLUGIN_MES, MenuChange.ChangeType.HIDE, MenuChange.TargetKind.NPC,
				-1, "Dead NPCs", null, "All options", "Built-in"));
		}
		if (getBoolConfig(GROUP_MES, "objectShiftClickWalkHere", false))
		{
			out.add(new MenuChange(PLUGIN_MES, MenuChange.ChangeType.SHIFT_CLICK_SWAP, MenuChange.TargetKind.OBJECT,
				-1, "Objects", null, WALK_HERE, "Built-in"));
		}
		if (getBoolConfig(GROUP_MES, "npcShiftClickWalkHere", false))
		{
			out.add(new MenuChange(PLUGIN_MES, MenuChange.ChangeType.SHIFT_CLICK_SWAP, MenuChange.TargetKind.NPC,
				-1, "NPCs", null, WALK_HERE, "Built-in"));
		}
		if (getBoolConfig(GROUP_MES, "swapGEAbort", false))
		{
			out.add(new MenuChange(PLUGIN_MES, MenuChange.ChangeType.SHIFT_CLICK_SWAP, MenuChange.TargetKind.UI,
				-1, "Grand Exchange offers", "View offer", "Abort offer", "Built-in"));
		}
		if (getBoolConfig(GROUP_MES, "groundItemShiftClickWalkHere", false))
		{
			out.add(new MenuChange(PLUGIN_MES, MenuChange.ChangeType.SHIFT_CLICK_SWAP, MenuChange.TargetKind.GROUND_ITEM,
				-1, "Ground items", null, WALK_HERE, "Built-in"));
		}

		// Explicit opt-in / non-default built-in swaps (only include when active & actually changing default behavior)
		addBuiltInBoolSwap(out, textRules, "swapBanker", true, MenuChange.TargetKind.NPC, "Bankers", "Talk-to", "Bank", "*bank*");
		addBuiltInBoolSwap(out, textRules, "swapExchange", true, MenuChange.TargetKind.NPC, "Grand Exchange Clerks", "Talk-to", "Exchange", "*clerk*");
		addBuiltInBoolSwap(out, textRules, "swapTravel", true, MenuChange.TargetKind.NPC, "Travel NPCs", "Talk-to", "Travel", null);
		addBuiltInBoolSwap(out, textRules, "swapTrade", true, MenuChange.TargetKind.NPC, "Shopkeepers", "Talk-to", "Trade", null);
		addBuiltInBoolSwap(out, textRules, "swapPay", true, MenuChange.TargetKind.NPC, "Farmers / Toll NPCs", "Talk-to", "Pay", null);
		addBuiltInBoolSwap(out, textRules, "swapAssignment", true, MenuChange.TargetKind.NPC, "Slayer Masters", "Talk-to", "Assignment", null);
		addBuiltInBoolSwap(out, textRules, "swapAdmire", true, MenuChange.TargetKind.OBJECT, "Mounted Skill Capes", "Admire", "Teleport", "*cape*");
		addBuiltInBoolSwap(out, textRules, "swapBirdhouseEmpty", true, MenuChange.TargetKind.OBJECT, "Birdhouses", "Interact", "Empty", "*birdhouse*");
		addBuiltInBoolSwap(out, textRules, "swapChase", true, MenuChange.TargetKind.NPC, "Cats", "Pick-up", "Chase", "*cat*");
		addBuiltInBoolSwap(out, textRules, "swapHelp", true, MenuChange.TargetKind.NPC, "Puro-Puro / NPCs", "Talk-to", "Help", null);
		addBuiltInBoolSwap(out, textRules, "swapQuick", true, MenuChange.TargetKind.OBJECT, "Quick-pass / Quick-enter", "Enter", "Quick-enter", null);
		addBuiltInBoolSwap(out, textRules, "swapBoxTrap", true, MenuChange.TargetKind.OBJECT, "Box traps", "Check", "Reset", "*box trap*");
		addBuiltInBoolSwap(out, textRules, "swapAbyssTeleport", true, MenuChange.TargetKind.NPC, "Mage of Zamorak", "Talk-to", "Teleport", "*mage of zamorak*");

		addBuiltInBoolSwap(out, textRules, "swapBones", false, MenuChange.TargetKind.ITEM, "Bones", "Bury", USE, "*bone*");
		addBuiltInBoolSwap(out, textRules, "swapHerbs", false, MenuChange.TargetKind.ITEM, "Grimy herbs", "Clean", USE, "grimy *");
		addBuiltInBoolSwap(out, textRules, "swapHarpoon", false, MenuChange.TargetKind.NPC, "Fishing spots", "Cage", "Harpoon", "*fishing spot*");
		addBuiltInBoolSwap(out, textRules, "swapBait", false, MenuChange.TargetKind.NPC, "Fishing spots", "Lure", "Bait", "*fishing spot*");
		addBuiltInBoolSwap(out, textRules, "swapJewelleryBox", false, MenuChange.TargetKind.OBJECT, "Jewellery box", "Teleport Menu", "Previous destination", "*jewellery box*");
		addBuiltInBoolSwap(out, textRules, "swapPortalNexus", false, MenuChange.TargetKind.OBJECT, "Portal Nexus", null, "Teleport Menu", "*portal nexus*");
		addBuiltInBoolSwap(out, textRules, "swapPrivate", false, MenuChange.TargetKind.OBJECT, "Boss instances", "Shared", "Private", null);
		addBuiltInBoolSwap(out, textRules, "swapPick", false, MenuChange.TargetKind.OBJECT, "Pickable plants", "Pick", "Pick-lots", null);
		addBuiltInBoolSwap(out, textRules, "swapTeleportItem", false, MenuChange.TargetKind.ITEM, "Teleport items", "Wear", "Rub", null);
		addBuiltInBoolSwap(out, textRules, "swapTeleToPoh", false, MenuChange.TargetKind.ITEM, "Construction / Max cape", "Wear", "Tele to POH", "*cape*");
		addBuiltInBoolSwap(out, textRules, "swapEssenceMineTeleport", false, MenuChange.TargetKind.NPC, "Essence mine wizards", "Talk-to", "Teleport", null);
		addBuiltInBoolSwap(out, textRules, "swapTan", false, MenuChange.TargetKind.UI, "Tanning", "Tan 1", "Tan All", null);
		addBuiltInBoolSwap(out, textRules, "swapDepositItems", false, MenuChange.TargetKind.NPC, "Peer the Seer", "Talk-to", "Deposit-items", "*peer the seer*");
		addBuiltInBoolSwap(out, textRules, "swapTemporossLeave", false, MenuChange.TargetKind.NPC, "Tempoross ferrymen", "Talk-to", "Leave", null);

		// Enum-based built-in swaps
		String fairyRing = getStringConfig(GROUP_MES, "swapFairyRing", "LAST_DESTINATION");
		if (!"OFF".equals(fairyRing))
		{
			String opt = mapFairyRing(fairyRing);
			if (opt != null)
			{
				out.add(new MenuChange(PLUGIN_MES, MenuChange.ChangeType.LEFT_CLICK_SWAP, MenuChange.TargetKind.OBJECT,
					-1, "Fairy rings", "Configure", opt, "Built-in"));
				textRules.add(new CompiledRule(opt, "fairy ring*", false));
			}
		}

		String homePortal = getStringConfig(GROUP_MES, "swapHomePortal", "HOME");
		if (!"ENTER".equals(homePortal))
		{
			String opt = mapHomePortal(homePortal);
			if (opt != null)
			{
				out.add(new MenuChange(PLUGIN_MES, MenuChange.ChangeType.LEFT_CLICK_SWAP, MenuChange.TargetKind.OBJECT,
					-1, "House portal", "Enter", opt, "Built-in"));
				textRules.add(new CompiledRule(opt, "*portal*", false));
			}
		}

		addEnumSwap(out, "bankWithdrawShiftClick", "OFF", MenuChange.ChangeType.SHIFT_CLICK_SWAP,
			MenuChange.TargetKind.UI, "Bank items", null, formatBankMode(getStringConfig(GROUP_MES, "bankWithdrawShiftClick", "OFF")));
		addEnumSwap(out, "bankDepositShiftClick", "OFF", MenuChange.ChangeType.SHIFT_CLICK_SWAP,
			MenuChange.TargetKind.UI, "Bank inventory", null, formatBankMode(getStringConfig(GROUP_MES, "bankDepositShiftClick", "OFF")));
		addEnumSwap(out, "shopBuy", "OFF", MenuChange.ChangeType.SHIFT_CLICK_SWAP,
			MenuChange.TargetKind.UI, "Shop items", "Value", formatShopMode(getStringConfig(GROUP_MES, "shopBuy", "OFF")));
		addEnumSwap(out, "shopSell", "OFF", MenuChange.ChangeType.SHIFT_CLICK_SWAP,
			MenuChange.TargetKind.UI, "Shop inventory", "Value", formatShopMode(getStringConfig(GROUP_MES, "shopSell", "OFF")));
		addEnumSwap(out, "swapGEItemCollect", "DEFAULT", MenuChange.ChangeType.LEFT_CLICK_SWAP,
			MenuChange.TargetKind.UI, "GE collect slots", null, formatEnumLabel(getStringConfig(GROUP_MES, "swapGEItemCollect", "DEFAULT")));
		addEnumSwap(out, "swapStairsLeftClick", "CLIMB", MenuChange.ChangeType.LEFT_CLICK_SWAP,
			MenuChange.TargetKind.OBJECT, "Staircases / Ladders", "Climb", formatEnumLabel(getStringConfig(GROUP_MES, "swapStairsLeftClick", "CLIMB")));
		addEnumSwap(out, "swapStairsShiftClick", "CLIMB", MenuChange.ChangeType.SHIFT_CLICK_SWAP,
			MenuChange.TargetKind.OBJECT, "Staircases / Ladders", "Climb", formatEnumLabel(getStringConfig(GROUP_MES, "swapStairsShiftClick", "CLIMB")));
		addEnumSwap(out, "swapKaramjaGloves", "WEAR", MenuChange.ChangeType.LEFT_CLICK_SWAP,
			MenuChange.TargetKind.ITEM, "Karamja gloves", "Wear", formatEnumLabel(getStringConfig(GROUP_MES, "swapKaramjaGloves", "WEAR")));
		addEnumSwap(out, "swapArdougneCloak", "WEAR", MenuChange.ChangeType.LEFT_CLICK_SWAP,
			MenuChange.TargetKind.ITEM, "Ardougne cloak", "Wear", mapArdougneCloak(getStringConfig(GROUP_MES, "swapArdougneCloak", "WEAR")));
		addEnumSwap(out, "swapRadasBlessing", "EQUIP", MenuChange.ChangeType.LEFT_CLICK_SWAP,
			MenuChange.TargetKind.ITEM, "Rada's blessing", "Equip", formatEnumLabel(getStringConfig(GROUP_MES, "swapRadasBlessing", "EQUIP")));
		addEnumSwap(out, "swapMorytaniaLegs", "WEAR", MenuChange.ChangeType.LEFT_CLICK_SWAP,
			MenuChange.TargetKind.ITEM, "Morytania legs", "Wear", mapMorytaniaLegs(getStringConfig(GROUP_MES, "swapMorytaniaLegs", "WEAR")));
		addEnumSwap(out, "swapDesertAmulet", "WEAR", MenuChange.ChangeType.LEFT_CLICK_SWAP,
			MenuChange.TargetKind.ITEM, "Desert amulet", "Wear", formatEnumLabel(getStringConfig(GROUP_MES, "swapDesertAmulet", "WEAR")));
	}

	private void addBuiltInBoolSwap(
		List<MenuChange> out,
		List<CompiledRule> textRules,
		String key,
		boolean defaultValue,
		MenuChange.TargetKind kind,
		String target,
		String original,
		String option,
		String targetMatchPattern)
	{
		if (getBoolConfig(GROUP_MES, key, defaultValue))
		{
			out.add(new MenuChange(PLUGIN_MES, MenuChange.ChangeType.LEFT_CLICK_SWAP, kind,
				-1, target, original, option, "Built-in"));
			if (targetMatchPattern != null)
			{
				textRules.add(new CompiledRule(option, targetMatchPattern, false));
			}
		}
	}

	private void addEnumSwap(
		List<MenuChange> out,
		String key,
		String defaultOffValue,
		MenuChange.ChangeType changeType,
		MenuChange.TargetKind kind,
		String target,
		String original,
		String formattedOption)
	{
		String raw = getStringConfig(GROUP_MES, key, defaultOffValue);
		if (raw != null && !raw.equals(defaultOffValue) && formattedOption != null && !formattedOption.isEmpty())
		{
			out.add(new MenuChange(PLUGIN_MES, changeType, kind, -1, target, original, formattedOption, "Built-in"));
		}
	}

	private void collectCustomMenuSwaps(List<MenuChange> out, List<CompiledRule> textRules)
	{
		parseTextRules(
			configManager.getConfiguration(GROUP_CUSTOM_MENU_SWAPS, "customSwaps"),
			PLUGIN_CUSTOM_MENU_SWAPS,
			MenuChange.ChangeType.LEFT_CLICK_SWAP,
			null,
			out,
			textRules
		);
		parseTextRules(
			configManager.getConfiguration(GROUP_CUSTOM_MENU_SWAPS, "customShiftSwaps"),
			PLUGIN_CUSTOM_MENU_SWAPS,
			MenuChange.ChangeType.SHIFT_CLICK_SWAP,
			null,
			out,
			textRules
		);
		parseTextRules(
			configManager.getConfiguration(GROUP_CUSTOM_MENU_SWAPS, "customHides"),
			PLUGIN_CUSTOM_MENU_SWAPS,
			MenuChange.ChangeType.HIDE,
			null,
			out,
			textRules
		);
		for (int i = 1; i <= MAX_HOTKEY_SWAPS; i++)
		{
			String rules = configManager.getConfiguration(GROUP_CUSTOM_MENU_SWAPS, "hotkey" + i + "Swaps");
			if (rules != null && !rules.trim().isEmpty())
			{
				parseTextRules(
					rules,
					PLUGIN_CUSTOM_MENU_SWAPS,
					MenuChange.ChangeType.HOTKEY_SWAP,
					"Hotkey " + i,
					out,
					textRules
				);
			}
		}
	}

	private void collectRegionMenuSwaps(List<MenuChange> out, List<CompiledRule> textRules)
	{
		String json = configManager.getConfiguration(GROUP_REGION_MENU_SWAPS, "profiles");
		if (json == null || json.trim().isEmpty())
		{
			return;
		}
		List<RegionProfileRecord> profiles;
		try
		{
			profiles = gson.fromJson(json, new TypeToken<List<RegionProfileRecord>>() {}.getType());
		}
		catch (JsonSyntaxException ex)
		{
			log.debug("Failed to parse Region Menu Swaps profiles", ex);
			return;
		}
		if (profiles == null)
		{
			return;
		}
		for (RegionProfileRecord profile : profiles)
		{
			if (profile == null || !profile.isEnabled())
			{
				continue;
			}
			String name = profile.getName() != null && !profile.getName().trim().isEmpty()
				? profile.getName().trim()
				: (profile.isGlobal() ? "Global" : "Region");
			parseTextRules(profile.getSwaps(), PLUGIN_REGION_MENU_SWAPS,
				MenuChange.ChangeType.LEFT_CLICK_SWAP, name, out, textRules);
			parseTextRules(profile.getShiftSwaps(), PLUGIN_REGION_MENU_SWAPS,
				MenuChange.ChangeType.SHIFT_CLICK_SWAP, name, out, textRules);
			parseTextRules(profile.getHides(), PLUGIN_REGION_MENU_SWAPS,
				MenuChange.ChangeType.HIDE, name, out, textRules);
		}
	}

	private void collectDropLists(List<MenuChange> out, Set<Integer> dropListItemIds)
	{
		if (getBoolConfig(GROUP_DROP_LISTS, "paused", false))
		{
			return;
		}
		String json = configManager.getConfiguration(GROUP_DROP_LISTS, "lists");
		if (json == null || json.trim().isEmpty())
		{
			return;
		}
		List<DropListRecord> lists;
		try
		{
			lists = gson.fromJson(json, new TypeToken<List<DropListRecord>>() {}.getType());
		}
		catch (JsonSyntaxException ex)
		{
			log.debug("Failed to parse Drop Lists config", ex);
			return;
		}
		if (lists == null)
		{
			return;
		}
		for (DropListRecord list : lists)
		{
			if (list == null || !list.isEnabled() || list.getItemIds() == null)
			{
				continue;
			}
			String listName = list.getName() != null && !list.getName().trim().isEmpty()
				? list.getName().trim()
				: null;
			for (Integer itemId : list.getItemIds())
			{
				if (itemId == null || itemId < 0)
				{
					continue;
				}
				dropListItemIds.add(itemId);
				ItemComposition item = itemManager.getItemComposition(itemId);
				if (item == null)
				{
					continue;
				}
				out.add(new MenuChange(
					PLUGIN_DROP_LISTS,
					MenuChange.ChangeType.LEFT_CLICK_SWAP,
					MenuChange.TargetKind.ITEM,
					item.getId(),
					safeItemName(item),
					getOriginalInventoryOption(item, false),
					DROP,
					listName
				));
			}
		}
	}

	private boolean collectGroundItems(List<MenuChange> out, List<CompiledRule> textRules)
	{
		boolean deprioritize = getBoolConfig(GROUP_GROUND_ITEMS, "deprioritizeHiddenItems", false);
		if (!deprioritize)
		{
			return false;
		}
		String hidden = configManager.getConfiguration(GROUP_GROUND_ITEMS, "hiddenItems");
		if (hidden != null && !hidden.trim().isEmpty())
		{
			for (String raw : hidden.split(","))
			{
				String item = raw.trim();
				if (item.isEmpty())
				{
					continue;
				}
				out.add(new MenuChange(
					PLUGIN_GROUND_ITEMS,
					MenuChange.ChangeType.DEPRIORITIZE,
					MenuChange.TargetKind.GROUND_ITEM,
					-1,
					item,
					null,
					"Take",
					"Hidden items"
				));
				textRules.add(new CompiledRule("take", item, true));
			}
		}
		int hideUnder = parseIntOrMinusOne(configManager.getConfiguration(GROUP_GROUND_ITEMS, "hideUnderValue"));
		if (hideUnder > 0)
		{
			out.add(new MenuChange(
				PLUGIN_GROUND_ITEMS,
				MenuChange.ChangeType.DEPRIORITIZE,
				MenuChange.TargetKind.GROUND_ITEM,
				-1,
				"Items under " + hideUnder + " gp",
				null,
				"Take",
				"Value threshold"
			));
		}
		return true;
	}

	private static void parseTextRules(
		String rawText,
		String pluginName,
		MenuChange.ChangeType changeType,
		String context,
		List<MenuChange> out,
		List<CompiledRule> textRules)
	{
		if (rawText == null || rawText.trim().isEmpty())
		{
			return;
		}
		boolean isHide = changeType == MenuChange.ChangeType.HIDE;
		String[] lines = rawText.split("\\R");
		for (String rawLine : lines)
		{
			String line = rawLine.trim();
			if (line.isEmpty() || line.startsWith("#") || line.startsWith("//"))
			{
				continue;
			}
			String[] parts = line.split(",", -1);
			String option = parts[0].trim();
			if (option.isEmpty())
			{
				continue;
			}
			String target = parts.length > 1 ? parts[1].trim() : "";
			String topOption = parts.length > 2 ? parts[2].trim() : "";
			String displayTarget = target.isEmpty() ? "*" : target;

			String original = (!isHide && !topOption.isEmpty()) ? topOption : null;
			out.add(new MenuChange(
				pluginName,
				changeType,
				MenuChange.TargetKind.RULE,
				-1,
				displayTarget,
				original,
				option,
				context
			));
			textRules.add(new CompiledRule(option, target, isHide));
		}
	}

	static String resolveInventoryItemOption(ItemComposition item, String config)
	{
		int number;
		try
		{
			number = Integer.parseInt(config);
		}
		catch (NumberFormatException ex)
		{
			return null;
		}
		if (number == -1)
		{
			return USE;
		}

		String[] options = item.getInventoryActions();
		if (options != null && number >= 0 && number < options.length)
		{
			return options[number];
		}

		// Options in a submenu are saved as the hash code of their text
		String[][] submenus = item.getSubops();
		if (submenus != null)
		{
			for (String[] submenu : submenus)
			{
				if (submenu == null)
				{
					continue;
				}
				for (String option : submenu)
				{
					if (option != null && option.hashCode() == number)
					{
						return option;
					}
				}
			}
		}
		return null;
	}

	static String resolveWornItemOption(ItemComposition item, String config)
	{
		int number;
		try
		{
			number = Integer.parseInt(config);
		}
		catch (NumberFormatException ex)
		{
			return null;
		}
		if (number == 1)
		{
			return REMOVE;
		}
		if (number >= 2 && number <= 9)
		{
			String op = item.getStringValue(ParamID.OC_ITEM_OP1 + (number - 2));
			return op != null && !op.isEmpty() ? op : null;
		}

		// Worn item subops are saved as the hashCode of the param string value
		for (int opIdx = 0; opIdx < 8; opIdx++)
		{
			String sub1 = item.getStringValue(ParamID.OC_ITEM_OP1_SUBOP1 + opIdx);
			if (sub1 != null && !sub1.isEmpty() && sub1.hashCode() == number)
			{
				return sub1;
			}
			for (int sub = 0; sub < 19; sub++)
			{
				String subOp = item.getStringValue(ParamID.OC_ITEM_OP1_SUBOP2 + (sub * 8) + opIdx);
				if (subOp != null && !subOp.isEmpty() && subOp.hashCode() == number)
				{
					return subOp;
				}
			}
		}
		return null;
	}

	static String resolveObjectOption(ObjectComposition obj, String config)
	{
		int number;
		try
		{
			number = Integer.parseInt(config);
		}
		catch (NumberFormatException ex)
		{
			return null;
		}
		if (number == -1)
		{
			return WALK_HERE;
		}

		EntityOps ops = obj.getOps();
		if (number >= 0 && number < 5)
		{
			if (ops != null)
			{
				String op = ops.getOp(number);
				if (op != null && !op.isEmpty())
				{
					return op;
				}
			}
			String[] actions = obj.getActions();
			if (actions != null && number < actions.length)
			{
				return actions[number];
			}
			return null;
		}

		// Subops are packed via ((subId + 1) << 8) | opIdx
		int opIdx = number & 0xFF;
		int subId = (number >>> 8) - 1;
		if (ops != null && subId >= 0)
		{
			EntityOps subOps = ops.getSubOps(opIdx);
			if (subOps != null)
			{
				return subOps.getOp(subId);
			}
		}
		return null;
	}

	static String resolveNpcOption(NPCComposition npc, String config)
	{
		int number;
		try
		{
			number = Integer.parseInt(config);
		}
		catch (NumberFormatException ex)
		{
			return null;
		}
		if (number == -1)
		{
			return WALK_HERE;
		}
		if (number >= 0 && number < 5)
		{
			String[] actions = npc.getActions();
			if (actions != null && number < actions.length && actions[number] != null && !actions[number].isEmpty())
			{
				return actions[number];
			}
			EntityOps ops = npc.getOps();
			if (ops != null)
			{
				return ops.getOp(number);
			}
		}
		return null;
	}

	private String resolveWidgetOp(int componentId, String suffix, int opId)
	{
		Widget widget = client.getWidget(componentId);
		if (widget != null)
		{
			String[] actions = widget.getActions();
			if (actions != null && opId >= 1 && opId <= actions.length)
			{
				String act = actions[opId - 1];
				if (act != null && !act.isEmpty())
				{
					return Text.removeTags(act);
				}
			}
		}
		String observed = observedWidgetOps.get(suffix + ":" + opId);
		if (observed != null && !observed.isEmpty())
		{
			return observed;
		}
		return "Option " + opId;
	}

	private String resolveWidgetTargetName(int componentId, String interfaceName)
	{
		Widget widget = client.getWidget(componentId);
		if (widget != null && widget.getName() != null && !widget.getName().isEmpty())
		{
			String cleaned = Text.removeTags(widget.getName()).trim();
			if (!cleaned.isEmpty())
			{
				return cleaned;
			}
		}
		return interfaceName + " (" + WidgetUtil.componentToId(componentId) + ")";
	}

	private static String describeInterface(int interfaceId)
	{
		switch (interfaceId)
		{
			case InterfaceID.BANKMAIN:
				return "Bank";
			case InterfaceID.BANK_DEPOSITBOX:
				return "Deposit box";
			case InterfaceID.SEED_VAULT:
			case InterfaceID.SEED_VAULT_DEPOSIT:
				return "Seed vault";
			case InterfaceID.SHOPMAIN:
				return "Shop";
			case InterfaceID.WORNITEMS:
				return "Equipment";
			case InterfaceID.MAGIC_SPELLBOOK:
				return "Spellbook";
			case InterfaceID.PRAYERBOOK:
				return "Prayer";
			case InterfaceID.GRAVESTONE_RETRIEVAL:
			case InterfaceID.GRAVESTONE_GENERIC:
				return "Gravestone";
			default:
				return "UI #" + interfaceId;
		}
	}

	private boolean isPluginActive(String pluginName)
	{
		for (Plugin plugin : pluginManager.getPlugins())
		{
			if (pluginName.equals(plugin.getName()))
			{
				return pluginManager.isPluginActive(plugin);
			}
		}
		return false;
	}

	private boolean getBoolConfig(String group, String key, boolean defaultValue)
	{
		String val = configManager.getConfiguration(group, key);
		if (val == null || val.isEmpty())
		{
			return defaultValue;
		}
		return "true".equalsIgnoreCase(val);
	}

	private String getStringConfig(String group, String key, String defaultValue)
	{
		String val = configManager.getConfiguration(group, key);
		return val == null || val.isEmpty() ? defaultValue : val;
	}

	private List<String> getKeys(String prefix)
	{
		List<String> keys = configManager.getConfigurationKeys(prefix);
		return keys != null ? keys : Collections.emptyList();
	}

	private static int parseIntOrMinusOne(String raw)
	{
		if (raw == null || raw.isEmpty())
		{
			return -1;
		}
		try
		{
			return Integer.parseInt(raw);
		}
		catch (NumberFormatException ex)
		{
			return -1;
		}
	}

	private static String safeItemName(ItemComposition item)
	{
		String name = item.getMembersName();
		if (name == null || name.isEmpty() || "null".equals(name))
		{
			name = item.getName();
		}
		return cleanName(name, "Item #" + item.getId());
	}

	private static String cleanName(String raw, String fallback)
	{
		if (raw == null || raw.isEmpty() || "null".equals(raw))
		{
			return fallback;
		}
		String stripped = raw.indexOf('<') == -1 ? raw : Text.removeTags(raw);
		return stripped.isEmpty() ? fallback : stripped;
	}

	private static String firstAction(String[] actions)
	{
		if (actions == null)
		{
			return null;
		}
		for (String action : actions)
		{
			if (action != null && !action.isEmpty())
			{
				return action;
			}
		}
		return null;
	}

	private static String mapFairyRing(String mode)
	{
		switch (mode)
		{
			case "LAST_DESTINATION":
				return "Last-destination";
			case "ZANARIS":
				return "Zanaris";
			case "CONFIGURE":
				return "Configure";
			default:
				return formatEnumLabel(mode);
		}
	}

	private static String mapHomePortal(String mode)
	{
		switch (mode)
		{
			case "HOME":
				return "Home";
			case "BUILD_MODE":
				return "Build mode";
			case "FRIENDS_HOUSE":
				return "Friend's house";
			default:
				return formatEnumLabel(mode);
		}
	}

	private static String mapArdougneCloak(String mode)
	{
		switch (mode)
		{
			case "MONASTERY":
				return "Monastery teleport";
			case "FARM":
				return "Farm teleport";
			default:
				return formatEnumLabel(mode);
		}
	}

	private static String mapMorytaniaLegs(String mode)
	{
		switch (mode)
		{
			case "ECTOFUNTUS":
				return "Ecto teleport";
			case "BURGH_DE_ROTT":
				return "Burgh teleport";
			default:
				return formatEnumLabel(mode);
		}
	}

	private static String formatBankMode(String mode)
	{
		if (mode == null || "OFF".equals(mode))
		{
			return null;
		}
		return formatEnumLabel(mode).replace(' ', '-');
	}

	private static String formatShopMode(String mode)
	{
		if (mode == null || "OFF".equals(mode))
		{
			return null;
		}
		return formatEnumLabel(mode);
	}

	private static String formatEnumLabel(String raw)
	{
		if (raw == null || raw.isEmpty())
		{
			return null;
		}
		String lower = raw.toLowerCase(Locale.ROOT).replace('_', ' ');
		return Character.toUpperCase(lower.charAt(0)) + lower.substring(1);
	}
}
