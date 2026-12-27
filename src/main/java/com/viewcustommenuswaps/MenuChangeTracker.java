package com.viewcustommenuswaps;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import javax.inject.Inject;
import javax.inject.Singleton;
import javax.swing.SwingUtilities;
import lombok.Setter;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.ItemComposition;
import net.runelite.api.KeyCode;
import net.runelite.api.Menu;
import net.runelite.api.MenuAction;
import net.runelite.api.MenuEntry;
import net.runelite.api.NPC;
import net.runelite.api.NPCComposition;
import net.runelite.api.ObjectComposition;
import net.runelite.api.events.MenuEntryAdded;
import net.runelite.api.events.MenuOpened;
import net.runelite.api.events.PostMenuSort;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.widgets.Widget;
import net.runelite.api.widgets.WidgetUtil;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.game.ItemManager;
import net.runelite.client.util.Text;

/**
 * Tracks all right-click menu modifications (swaps, shift-click swaps, hides, deprioritizations,
 * and renames) across items, worn gear, objects, NPCs, ground items, UI widgets, and players.
 *
 * Combines up-front config inspection from known plugins with live menu diffing so changes
 * made by any other plugin are captured as you hover or right-click in-game.
 */
@Singleton
class MenuChangeTracker
{
	private static final String WALK_HERE = "Walk here";
	private static final String CANCEL = "Cancel";
	private static final int MAX_TRACKED_FRAME_ENTRIES = 256;

	private static final class EntrySnapshot
	{
		final String rawOption;
		final String rawTarget;
		final MenuAction type;
		final int identifier;
		final int param0;
		final int param1;
		final int itemId;
		final int widgetId;
		final int npcCompositionId;
		final boolean deprioritized;

		EntrySnapshot(MenuEntry entry)
		{
			this.rawOption = entry.getOption() != null ? entry.getOption() : "";
			this.rawTarget = entry.getTarget() != null ? entry.getTarget() : "";
			this.type = entry.getType();
			this.identifier = entry.getIdentifier();
			this.param0 = entry.getParam0();
			this.param1 = entry.getParam1();
			Widget w = entry.getWidget();
			this.widgetId = w != null ? w.getId() : -1;
			this.itemId = resolveEntryItemId(entry, w);
			NPC npc = entry.getNpc();
			if (npc != null)
			{
				NPCComposition comp = npc.getTransformedComposition();
				this.npcCompositionId = comp != null ? comp.getId() : npc.getId();
			}
			else
			{
				this.npcCompositionId = -1;
			}
			this.deprioritized = entry.isDeprioritized();
		}

		boolean matchesIdentity(MenuEntry other)
		{
			return other.getType() == type
				&& other.getIdentifier() == identifier
				&& other.getParam0() == param0
				&& other.getParam1() == param1;
		}
	}

	private static final class ItemMeta
	{
		final int id;
		final String name;
		final String originalLeftOption;
		final String originalShiftOption;

		ItemMeta(int id, String name, String originalLeftOption, String originalShiftOption)
		{
			this.id = id;
			this.name = name;
			this.originalLeftOption = originalLeftOption;
			this.originalShiftOption = originalShiftOption;
		}
	}

	@Inject
	private Client client;

	@Inject
	private ClientThread clientThread;

	@Inject
	private ItemManager itemManager;

	@Inject
	private ConfigMenuChangeCollector configCollector;

	/** Called on the client thread whenever live-observed changes are added, updated, or removed. */
	@Setter
	private Runnable changeListener = () -> {};

	// Client-thread-only caches
	private final List<EntrySnapshot> frameAdded = new ArrayList<>();
	private final List<EntrySnapshot> preSortEntries = new ArrayList<>();
	private final List<EntrySnapshot> preOpenedEntries = new ArrayList<>();
	private final Map<String, MenuChange> observedChanges = new LinkedHashMap<>();
	private final Map<Integer, ItemMeta> itemMetaCache = new HashMap<>();
	private final List<EventBus.Subscriber> subscriptions = new ArrayList<>();

	private ConfigMenuChangeCollector.Snapshot cachedConfigSnapshot;
	private long lastHoverFingerprint = Long.MIN_VALUE;

	void register(EventBus eventBus)
	{
		unregister(eventBus);
		subscriptions.add(eventBus.register(MenuEntryAdded.class, this::onMenuEntryAdded, Float.MAX_VALUE));
		subscriptions.add(eventBus.register(PostMenuSort.class, this::onPostMenuSortBefore, Float.MAX_VALUE));
		subscriptions.add(eventBus.register(PostMenuSort.class, this::onPostMenuSortAfter, -Float.MAX_VALUE));
		subscriptions.add(eventBus.register(MenuOpened.class, this::onMenuOpenedBefore, Float.MAX_VALUE));
		subscriptions.add(eventBus.register(MenuOpened.class, this::onMenuOpenedAfter, -Float.MAX_VALUE));
	}

	void unregister(EventBus eventBus)
	{
		for (EventBus.Subscriber sub : subscriptions)
		{
			eventBus.unregister(sub);
		}
		subscriptions.clear();
	}

	void invalidateConfig()
	{
		clientThread.invoke(() -> cachedConfigSnapshot = null);
	}

	/** Must be called on the client thread when item definitions may have changed (e.g. world type). */
	void clearItemDefinitions()
	{
		lastHoverFingerprint = Long.MIN_VALUE;
		itemMetaCache.clear();
		cachedConfigSnapshot = null;
	}

	/** Clears all cached config snapshots and observed changes. Safe to call from any thread. */
	void clear()
	{
		clientThread.invoke(() ->
		{
			frameAdded.clear();
			preSortEntries.clear();
			preOpenedEntries.clear();
			itemMetaCache.clear();
			configCollector.clearWidgetOps();
			cachedConfigSnapshot = null;
			lastHoverFingerprint = Long.MIN_VALUE;
			if (!observedChanges.isEmpty())
			{
				observedChanges.clear();
				changeListener.run();
			}
		});
	}

	// Capture every vanilla entry the game engine inserts before plugins touch it
	void onMenuEntryAdded(MenuEntryAdded event)
	{
		if (client.isMenuOpen() || client.isWidgetSelected())
		{
			return;
		}
		MenuEntry entry = event.getMenuEntry();
		if (entry == null)
		{
			return;
		}
		Menu menu = client.getMenu();
		if (menu != null)
		{
			MenuEntry[] current = menu.getMenuEntries();
			if (current != null && current.length <= 2 && frameAdded.size() > 1)
			{
				frameAdded.clear();
			}
		}
		if (frameAdded.size() < MAX_TRACKED_FRAME_ENTRIES)
		{
			frameAdded.add(new EntrySnapshot(entry));
		}
	}

	// Snapshot the sorted menu before any plugin's PostMenuSort runs
	void onPostMenuSortBefore(PostMenuSort event)
	{
		preSortEntries.clear();
		if (client.isMenuOpen() || client.isWidgetSelected())
		{
			return;
		}
		Menu menu = client.getMenu();
		if (menu == null)
		{
			return;
		}
		MenuEntry[] entries = menu.getMenuEntries();
		if (entries == null)
		{
			return;
		}
		for (MenuEntry entry : entries)
		{
			if (entry != null)
			{
				preSortEntries.add(new EntrySnapshot(entry));
			}
		}
	}

	// Compare the final menu after all plugins have modified it
	void onPostMenuSortAfter(PostMenuSort event)
	{
		try
		{
			if (client.isMenuOpen() || client.isWidgetSelected())
			{
				return;
			}
			Menu menu = client.getMenu();
			if (menu == null)
			{
				return;
			}
			MenuEntry[] finalEntries = menu.getMenuEntries();
			if (finalEntries == null || finalEntries.length == 0)
			{
				return;
			}

			boolean shift = client.isKeyPressed(KeyCode.KC_SHIFT);
			MenuEntry top = finalEntries[finalEntries.length - 1];
			long fingerprint = computeFingerprint(shift, finalEntries.length, top, frameAdded.size());
			if (fingerprint == lastHoverFingerprint)
			{
				return;
			}
			lastHoverFingerprint = fingerprint;

			boolean changed = false;
			changed |= learnWidgetOps(finalEntries);
			changed |= observeTopSwap(finalEntries, shift);
			if (!frameAdded.isEmpty())
			{
				changed |= observeHiddenAndRenamedEntries(frameAdded, finalEntries);
			}
			if (changed)
			{
				changeListener.run();
			}
		}
		finally
		{
			frameAdded.clear();
			preSortEntries.clear();
		}
	}

	void onMenuOpenedBefore(MenuOpened event)
	{
		preOpenedEntries.clear();
		MenuEntry[] entries = event.getMenuEntries();
		if (entries == null)
		{
			return;
		}
		for (MenuEntry entry : entries)
		{
			if (entry != null)
			{
				preOpenedEntries.add(new EntrySnapshot(entry));
			}
		}
	}

	void onMenuOpenedAfter(MenuOpened event)
	{
		try
		{
			if (preOpenedEntries.isEmpty())
			{
				return;
			}
			MenuEntry[] finalEntries = event.getMenuEntries();
			if (finalEntries == null || finalEntries.length == 0)
			{
				return;
			}
			if (observeHiddenAndRenamedEntries(preOpenedEntries, finalEntries))
			{
				changeListener.run();
			}
		}
		finally
		{
			preOpenedEntries.clear();
		}
	}

	/**
	 * Collects all configured and live-observed menu changes and passes them to the callback on the EDT.
	 */
	void getMenuChanges(Consumer<List<MenuChange>> callback)
	{
		clientThread.invoke(() ->
		{
			if (client.getGameState().ordinal() < GameState.LOGIN_SCREEN.ordinal())
			{
				return false;
			}

			final List<MenuChange> changes = collectAllChanges();
			SwingUtilities.invokeLater(() -> callback.accept(changes));
			return true;
		});
	}

	private ConfigMenuChangeCollector.Snapshot getConfigSnapshot()
	{
		if (cachedConfigSnapshot == null)
		{
			cachedConfigSnapshot = configCollector.collect();
		}
		return cachedConfigSnapshot;
	}

	private List<MenuChange> collectAllChanges()
	{
		ConfigMenuChangeCollector.Snapshot snapshot = getConfigSnapshot();
		List<MenuChange> all = new ArrayList<>(snapshot.changes.size() + observedChanges.size());
		all.addAll(snapshot.changes);

		for (MenuChange observed : observedChanges.values())
		{
			if (!isObservedStillExplainedByConfig(observed, snapshot))
			{
				all.add(observed);
			}
		}

		all.sort(Comparator
			.comparing(MenuChange::getPlugin, MenuChangeTracker::comparePluginNames)
			.thenComparing(MenuChange::getTarget, String.CASE_INSENSITIVE_ORDER)
			.thenComparing(MenuChange::getChangeType)
			.thenComparing(MenuChange::getOption, String.CASE_INSENSITIVE_ORDER));
		return all;
	}

	private static int comparePluginNames(String a, String b)
	{
		if (a.equals(b))
		{
			return 0;
		}
		// Keep "Other plugins" at the end
		if (ConfigMenuChangeCollector.PLUGIN_OTHER.equals(a))
		{
			return 1;
		}
		if (ConfigMenuChangeCollector.PLUGIN_OTHER.equals(b))
		{
			return -1;
		}
		return a.compareToIgnoreCase(b);
	}

	private boolean learnWidgetOps(MenuEntry[] entries)
	{
		boolean learnedNew = false;
		for (MenuEntry entry : entries)
		{
			if (entry == null)
			{
				continue;
			}
			Widget widget = entry.getWidget();
			if (widget == null)
			{
				continue;
			}
			int iface = WidgetUtil.componentToInterface(widget.getId());
			if (iface == InterfaceID.INVENTORY || iface == InterfaceID.WORNITEMS)
			{
				continue;
			}
			MenuAction type = entry.getType();
			if (type == MenuAction.CC_OP || type == MenuAction.CC_OP_LOW_PRIORITY)
			{
				int opId = entry.getIdentifier();
				String opt = stripTags(entry.getOption());
				if (opId > 0 && !opt.isEmpty())
				{
					configCollector.recordWidgetOp(widget.getId(), opId, opt);
					if (cachedConfigSnapshot != null && cachedConfigSnapshot.mesActive
						&& configCollector.hasMesUiSwap(widget.getId(), widget.getItemId(), false))
					{
						cachedConfigSnapshot = null;
						learnedNew = true;
					}
				}
			}
		}
		return learnedNew;
	}

	private boolean observeTopSwap(MenuEntry[] finalEntries, boolean shift)
	{
		MenuEntry top = finalEntries[finalEntries.length - 1];
		if (top == null)
		{
			return false;
		}
		String finalOption = stripTags(top.getOption());
		if (finalOption.isEmpty() || CANCEL.equals(finalOption))
		{
			return false;
		}

		// Inventory item special path: uses ItemComposition directly for exact vanilla left/shift-click
		Widget topWidget = top.getWidget();
		if (topWidget != null && topWidget.getItemId() > 0
			&& WidgetUtil.componentToInterface(topWidget.getId()) == InterfaceID.INVENTORY
			&& isInventoryAction(top.getType()))
		{
			return observeInventoryItemSwap(topWidget.getItemId(), finalOption, shift);
		}

		// General path for objects, NPCs, worn items, UI widgets, ground items, and players
		EntrySnapshot vanillaTop = findVanillaTopEntry();
		if (vanillaTop == null || isIgnoredSystemAction(vanillaTop.type))
		{
			return false;
		}
		String vanillaOption = stripTags(vanillaTop.rawOption);
		if (vanillaOption.isEmpty() || CANCEL.equals(vanillaOption) || WALK_HERE.equals(vanillaOption))
		{
			return false;
		}

		MenuChange.TargetKind kind = classifyTargetKind(vanillaTop.type, vanillaTop.widgetId);
		if (kind == null)
		{
			return false;
		}

		String targetName = resolveTargetDisplayName(vanillaTop, kind);
		if (targetName.isEmpty())
		{
			return false;
		}

		MenuChange.ChangeType changeType = shift
			? MenuChange.ChangeType.SHIFT_CLICK_SWAP
			: MenuChange.ChangeType.LEFT_CLICK_SWAP;
		String obsKey = swapKey(kind, targetName, changeType);

		if (finalOption.equalsIgnoreCase(vanillaOption))
		{
			return observedChanges.remove(obsKey) != null;
		}

		// Ensure the final top is either for the same target or Walk here (entity deprioritized)
		String finalTarget = stripTags(top.getTarget());
		String vanillaTarget = stripTags(vanillaTop.rawTarget);
		if (!WALK_HERE.equals(finalOption)
			&& !finalTarget.isEmpty()
			&& !vanillaTarget.isEmpty()
			&& !finalTarget.equalsIgnoreCase(vanillaTarget))
		{
			return false;
		}

		ConfigMenuChangeCollector.Snapshot snapshot = getConfigSnapshot();
		if (isGeneralSwapExplained(vanillaTop, kind, targetName, finalOption, shift, snapshot))
		{
			return observedChanges.remove(obsKey) != null;
		}

		MenuChange change = new MenuChange(
			ConfigMenuChangeCollector.PLUGIN_OTHER,
			changeType,
			kind,
			vanillaTop.itemId,
			targetName,
			vanillaOption,
			finalOption,
			"Observed"
		);
		MenuChange prev = observedChanges.put(obsKey, change);
		return !Objects.equals(prev, change);
	}

	private boolean observeInventoryItemSwap(int itemId, String finalOption, boolean shift)
	{
		ItemMeta meta = getItemMeta(itemId);
		String vanillaOption = shift ? meta.originalShiftOption : meta.originalLeftOption;
		MenuChange.ChangeType changeType = shift
			? MenuChange.ChangeType.SHIFT_CLICK_SWAP
			: MenuChange.ChangeType.LEFT_CLICK_SWAP;
		String obsKey = swapKey(MenuChange.TargetKind.ITEM, String.valueOf(itemId), changeType);

		// When holding Shift, OSRS itself can swap to Shift-drop before plugins run.
		// If preSortEntries already had finalOption at the top, no plugin changed it.
		if (shift)
		{
			if (preSortEntries.isEmpty())
			{
				return false;
			}
			EntrySnapshot preTop = preSortEntries.get(preSortEntries.size() - 1);
			String preTopOption = stripTags(preTop.rawOption);
			if (finalOption.equalsIgnoreCase(preTopOption))
			{
				return observedChanges.remove(obsKey) != null;
			}
			if (!preTopOption.isEmpty())
			{
				vanillaOption = preTopOption;
			}
		}

		ConfigMenuChangeCollector.Snapshot snapshot = getConfigSnapshot();
		String expected = getExpectedInventoryOption(itemId, meta, shift, snapshot);
		if (finalOption.equalsIgnoreCase(expected)
			|| matchesTextRule(snapshot.textRules, finalOption, meta.name, false))
		{
			return observedChanges.remove(obsKey) != null;
		}

		MenuChange change = new MenuChange(
			ConfigMenuChangeCollector.PLUGIN_OTHER,
			changeType,
			MenuChange.TargetKind.ITEM,
			meta.id,
			meta.name,
			vanillaOption,
			finalOption,
			"Observed"
		);
		MenuChange prev = observedChanges.put(obsKey, change);
		return !Objects.equals(prev, change);
	}

	private boolean observeHiddenAndRenamedEntries(List<EntrySnapshot> baseline, MenuEntry[] finalEntries)
	{
		boolean changed = false;
		ConfigMenuChangeCollector.Snapshot snapshot = getConfigSnapshot();

		for (EntrySnapshot ve : baseline)
		{
			if (isIgnoredSystemAction(ve.type))
			{
				continue;
			}
			String vanillaOption = stripTags(ve.rawOption);
			if (vanillaOption.isEmpty() || CANCEL.equals(vanillaOption) || WALK_HERE.equals(vanillaOption))
			{
				continue;
			}
			MenuChange.TargetKind kind = classifyTargetKind(ve.type, ve.widgetId);
			if (kind == null)
			{
				continue;
			}
			String targetName = resolveTargetDisplayName(ve, kind);
			if (targetName.isEmpty())
			{
				continue;
			}

			String hideObsKey = hideKey(kind, targetName, vanillaOption);
			String renameObsKey = renameKey(kind, targetName, vanillaOption);

			MenuEntry matchedByIdentity = findMatchingEntryByIdentity(finalEntries, ve);
			if (matchedByIdentity != null)
			{
				// Still present -> not hidden
				changed |= observedChanges.remove(hideObsKey) != null;

				// Check if renamed in place (same target, different option text)
				String currentOption = stripTags(matchedByIdentity.getOption());
				if (!currentOption.isEmpty() && !currentOption.equalsIgnoreCase(vanillaOption))
				{
					MenuChange rename = new MenuChange(
						ConfigMenuChangeCollector.PLUGIN_OTHER,
						MenuChange.ChangeType.RENAME,
						kind,
						ve.itemId,
						targetName,
						vanillaOption,
						currentOption,
						"Observed"
					);
					MenuChange prev = observedChanges.put(renameObsKey, rename);
					changed |= !Objects.equals(prev, rename);
				}
				else
				{
					changed |= observedChanges.remove(renameObsKey) != null;
				}
				continue;
			}

			// Check if present by option + target (e.g., cloned entry or moved to submenu)
			if (containsOptionAndTarget(finalEntries, vanillaOption, stripTags(ve.rawTarget)))
			{
				changed |= observedChanges.remove(hideObsKey) != null;
				continue;
			}

			// Entry disappeared -> hidden / removed by a plugin!
			if (isHideExplained(kind, targetName, vanillaOption, snapshot))
			{
				changed |= observedChanges.remove(hideObsKey) != null;
				continue;
			}

			MenuChange hide = new MenuChange(
				ConfigMenuChangeCollector.PLUGIN_OTHER,
				MenuChange.ChangeType.HIDE,
				kind,
				ve.itemId,
				targetName,
				null,
				vanillaOption,
				"Observed"
			);
			MenuChange prev = observedChanges.put(hideObsKey, hide);
			changed |= !Objects.equals(prev, hide);
		}

		return changed;
	}

	private EntrySnapshot findVanillaTopEntry()
	{
		// Prefer pre-PostMenuSort snapshot if frameAdded is empty; otherwise pick the last
		// non-deprioritized, non-Cancel entry that the engine inserted before plugins ran.
		if (!frameAdded.isEmpty())
		{
			for (int i = frameAdded.size() - 1; i >= 0; i--)
			{
				EntrySnapshot es = frameAdded.get(i);
				if (!es.deprioritized && es.type != MenuAction.CANCEL && !isRuneLiteAction(es.type))
				{
					return es;
				}
			}
		}
		if (!preSortEntries.isEmpty())
		{
			return preSortEntries.get(preSortEntries.size() - 1);
		}
		return null;
	}

	private String getExpectedInventoryOption(
		int itemId,
		ItemMeta meta,
		boolean shift,
		ConfigMenuChangeCollector.Snapshot snapshot)
	{
		if (snapshot.mesActive && (shift ? snapshot.mesShiftClickEnabled : snapshot.mesLeftClickEnabled))
		{
			String mesOpt = configCollector.getMesInventorySwapOption(itemId, shift);
			if (mesOpt != null)
			{
				return mesOpt;
			}
		}
		if (!shift && snapshot.dropListItemIds.contains(itemId))
		{
			return "Drop";
		}
		return shift ? meta.originalShiftOption : meta.originalLeftOption;
	}

	private boolean isGeneralSwapExplained(
		EntrySnapshot vanillaTop,
		MenuChange.TargetKind kind,
		String targetName,
		String finalOption,
		boolean shift,
		ConfigMenuChangeCollector.Snapshot snapshot)
	{
		if (matchesTextRule(snapshot.textRules, finalOption, targetName, false))
		{
			return true;
		}
		if (!snapshot.mesActive)
		{
			return false;
		}
		switch (kind)
		{
			case WORN_ITEM:
				if (vanillaTop.itemId >= 0 && (shift ? snapshot.mesShiftClickEnabled : snapshot.mesLeftClickEnabled))
				{
					String opt = configCollector.getMesWornItemSwapOption(vanillaTop.itemId, shift);
					return opt != null && opt.equalsIgnoreCase(finalOption);
				}
				return false;
			case OBJECT:
				if (shift && snapshot.mesObjectShiftWalkHere && WALK_HERE.equals(finalOption))
				{
					return true;
				}
				if (snapshot.mesObjectEnabled)
				{
					int objId = resolveObjectId(vanillaTop.identifier);
					String opt = configCollector.getMesObjectSwapOption(objId, shift);
					return opt != null && opt.equalsIgnoreCase(finalOption);
				}
				return false;
			case NPC:
				if (shift && snapshot.mesNpcShiftWalkHere && WALK_HERE.equals(finalOption))
				{
					return true;
				}
				if (snapshot.mesNpcEnabled && vanillaTop.npcCompositionId >= 0)
				{
					String opt = configCollector.getMesNpcSwapOption(vanillaTop.npcCompositionId, shift);
					return opt != null && opt.equalsIgnoreCase(finalOption);
				}
				return false;
			case GROUND_ITEM:
				if (shift && snapshot.mesGroundItemShiftWalkHere && WALK_HERE.equals(finalOption))
				{
					return true;
				}
				return snapshot.groundItemsDeprioritizeHidden && WALK_HERE.equals(finalOption);
			case UI:
				return vanillaTop.widgetId > 0
					&& (shift ? snapshot.mesShiftClickEnabled : snapshot.mesLeftClickEnabled)
					&& configCollector.hasMesUiSwap(vanillaTop.widgetId, vanillaTop.itemId, shift);
			default:
				return false;
		}
	}

	private boolean isHideExplained(
		MenuChange.TargetKind kind,
		String targetName,
		String hiddenOption,
		ConfigMenuChangeCollector.Snapshot snapshot)
	{
		if (matchesTextRule(snapshot.textRules, hiddenOption, targetName, true))
		{
			return true;
		}
		return kind == MenuChange.TargetKind.NPC && snapshot.mesRemoveDeadNpcs;
	}

	private boolean isObservedStillExplainedByConfig(MenuChange observed, ConfigMenuChangeCollector.Snapshot snapshot)
	{
		if (observed.getChangeType() == MenuChange.ChangeType.HIDE)
		{
			return isHideExplained(observed.getTargetKind(), observed.getTarget(), observed.getOption(), snapshot);
		}
		if (observed.getChangeType() == MenuChange.ChangeType.LEFT_CLICK_SWAP
			|| observed.getChangeType() == MenuChange.ChangeType.SHIFT_CLICK_SWAP)
		{
			boolean shift = observed.getChangeType() == MenuChange.ChangeType.SHIFT_CLICK_SWAP;
			if (observed.getTargetKind() == MenuChange.TargetKind.ITEM && observed.getItemId() >= 0)
			{
				ItemMeta meta = getItemMeta(observed.getItemId());
				String expected = getExpectedInventoryOption(observed.getItemId(), meta, shift, snapshot);
				if (observed.getOption().equalsIgnoreCase(expected))
				{
					return true;
				}
			}
			return matchesTextRule(snapshot.textRules, observed.getOption(), observed.getTarget(), false);
		}
		return false;
	}

	private static boolean matchesTextRule(
		List<ConfigMenuChangeCollector.CompiledRule> rules,
		String option,
		String target,
		boolean isHide)
	{
		for (ConfigMenuChangeCollector.CompiledRule rule : rules)
		{
			if (rule.matches(option, target, isHide))
			{
				return true;
			}
		}
		return false;
	}

	private int resolveObjectId(int objectId)
	{
		ObjectComposition obj = client.getObjectDefinition(objectId);
		if (obj != null && obj.getImpostorIds() != null)
		{
			ObjectComposition imp = obj.getImpostor();
			if (imp != null)
			{
				return imp.getId();
			}
		}
		return objectId;
	}

	private ItemMeta getItemMeta(int itemId)
	{
		ItemMeta meta = itemMetaCache.get(itemId);
		if (meta == null)
		{
			ItemComposition item = itemManager.getItemComposition(itemId);
			String name = item.getMembersName();
			if (name == null || name.isEmpty())
			{
				name = item.getName();
			}
			meta = new ItemMeta(
				item.getId(),
				name != null ? name : ("Item #" + itemId),
				ConfigMenuChangeCollector.getOriginalInventoryOption(item, false),
				ConfigMenuChangeCollector.getOriginalInventoryOption(item, true)
			);
			itemMetaCache.put(itemId, meta);
		}
		return meta;
	}

	private static MenuEntry findMatchingEntryByIdentity(MenuEntry[] entries, EntrySnapshot target)
	{
		for (MenuEntry entry : entries)
		{
			if (entry == null)
			{
				continue;
			}
			if (target.matchesIdentity(entry))
			{
				return entry;
			}
			Menu sub = entry.getSubMenu();
			if (sub != null)
			{
				MenuEntry[] subEntries = sub.getMenuEntries();
				if (subEntries != null)
				{
					MenuEntry found = findMatchingEntryByIdentity(subEntries, target);
					if (found != null)
					{
						return found;
					}
				}
			}
		}
		return null;
	}

	private static boolean containsOptionAndTarget(MenuEntry[] entries, String option, String target)
	{
		for (MenuEntry entry : entries)
		{
			if (entry == null)
			{
				continue;
			}
			String entryOpt = stripTags(entry.getOption());
			String entryTarget = stripTags(entry.getTarget());
			if (entryOpt.equalsIgnoreCase(option)
				&& (target.isEmpty() || entryTarget.isEmpty() || entryTarget.equalsIgnoreCase(target)))
			{
				return true;
			}
			Menu sub = entry.getSubMenu();
			if (sub != null)
			{
				MenuEntry[] subEntries = sub.getMenuEntries();
				if (subEntries != null && containsOptionAndTarget(subEntries, option, target))
				{
					return true;
				}
			}
		}
		return false;
	}

	private String resolveTargetDisplayName(EntrySnapshot snapshot, MenuChange.TargetKind kind)
	{
		String cleaned = stripTags(snapshot.rawTarget).trim();
		if (!cleaned.isEmpty())
		{
			return cleaned;
		}
		if (snapshot.itemId >= 0)
		{
			return getItemMeta(snapshot.itemId).name;
		}
		if (kind == MenuChange.TargetKind.UI && snapshot.widgetId > 0)
		{
			return "UI #" + WidgetUtil.componentToInterface(snapshot.widgetId);
		}
		return "";
	}

	private static int resolveEntryItemId(MenuEntry entry, Widget widget)
	{
		int itemId = entry.getItemId();
		if (itemId > 0)
		{
			return itemId;
		}
		if (widget != null)
		{
			if (widget.getItemId() > 0)
			{
				return widget.getItemId();
			}
			if (WidgetUtil.componentToInterface(widget.getId()) == InterfaceID.WORNITEMS)
			{
				Widget child = widget.getChild(1);
				if (child != null && child.getItemId() > 0)
				{
					return child.getItemId();
				}
			}
		}
		return -1;
	}

	private static MenuChange.TargetKind classifyTargetKind(MenuAction type, int widgetId)
	{
		if (widgetId > 0)
		{
			int iface = WidgetUtil.componentToInterface(widgetId);
			if (iface == InterfaceID.INVENTORY)
			{
				return MenuChange.TargetKind.ITEM;
			}
			if (iface == InterfaceID.WORNITEMS)
			{
				return MenuChange.TargetKind.WORN_ITEM;
			}
			return MenuChange.TargetKind.UI;
		}
		if (type == null)
		{
			return null;
		}
		switch (type)
		{
			case GAME_OBJECT_FIRST_OPTION:
			case GAME_OBJECT_SECOND_OPTION:
			case GAME_OBJECT_THIRD_OPTION:
			case GAME_OBJECT_FOURTH_OPTION:
			case GAME_OBJECT_FIFTH_OPTION:
			case EXAMINE_OBJECT:
			case WIDGET_TARGET_ON_GAME_OBJECT:
				return MenuChange.TargetKind.OBJECT;
			case NPC_FIRST_OPTION:
			case NPC_SECOND_OPTION:
			case NPC_THIRD_OPTION:
			case NPC_FOURTH_OPTION:
			case NPC_FIFTH_OPTION:
			case EXAMINE_NPC:
			case WIDGET_TARGET_ON_NPC:
				return MenuChange.TargetKind.NPC;
			case GROUND_ITEM_FIRST_OPTION:
			case GROUND_ITEM_SECOND_OPTION:
			case GROUND_ITEM_THIRD_OPTION:
			case GROUND_ITEM_FOURTH_OPTION:
			case GROUND_ITEM_FIFTH_OPTION:
			case EXAMINE_ITEM_GROUND:
			case WIDGET_TARGET_ON_GROUND_ITEM:
				return MenuChange.TargetKind.GROUND_ITEM;
			case PLAYER_FIRST_OPTION:
			case PLAYER_SECOND_OPTION:
			case PLAYER_THIRD_OPTION:
			case PLAYER_FOURTH_OPTION:
			case PLAYER_FIFTH_OPTION:
			case PLAYER_SIXTH_OPTION:
			case PLAYER_SEVENTH_OPTION:
			case PLAYER_EIGHTH_OPTION:
			case WIDGET_TARGET_ON_PLAYER:
				return MenuChange.TargetKind.PLAYER;
			case ITEM_FIRST_OPTION:
			case ITEM_SECOND_OPTION:
			case ITEM_THIRD_OPTION:
			case ITEM_FOURTH_OPTION:
			case ITEM_FIFTH_OPTION:
			case ITEM_USE:
			case EXAMINE_ITEM:
				return MenuChange.TargetKind.ITEM;
			case CC_OP:
			case CC_OP_LOW_PRIORITY:
			case WIDGET_FIRST_OPTION:
			case WIDGET_SECOND_OPTION:
			case WIDGET_THIRD_OPTION:
			case WIDGET_FOURTH_OPTION:
			case WIDGET_FIFTH_OPTION:
			case WIDGET_TARGET:
			case WIDGET_TYPE_1:
			case WIDGET_TYPE_4:
			case WIDGET_TYPE_5:
			case WIDGET_CONTINUE:
				return MenuChange.TargetKind.UI;
			default:
				return null;
		}
	}

	private static boolean isInventoryAction(MenuAction type)
	{
		if (type == null)
		{
			return true;
		}
		switch (type)
		{
			case CC_OP:
			case CC_OP_LOW_PRIORITY:
			case WIDGET_TARGET:
			case WIDGET_FIRST_OPTION:
			case WIDGET_SECOND_OPTION:
			case WIDGET_THIRD_OPTION:
			case WIDGET_FOURTH_OPTION:
			case WIDGET_FIFTH_OPTION:
			case ITEM_FIRST_OPTION:
			case ITEM_SECOND_OPTION:
			case ITEM_THIRD_OPTION:
			case ITEM_FOURTH_OPTION:
			case ITEM_FIFTH_OPTION:
			case ITEM_USE:
			case EXAMINE_ITEM:
			case RUNELITE:
			case RUNELITE_WIDGET:
			case RUNELITE_HIGH_PRIORITY:
			case RUNELITE_LOW_PRIORITY:
				return true;
			default:
				return false;
		}
	}

	private static boolean isIgnoredSystemAction(MenuAction type)
	{
		return type == null || type == MenuAction.CANCEL || type == MenuAction.WALK || isRuneLiteAction(type);
	}

	private static boolean isRuneLiteAction(MenuAction type)
	{
		if (type == null)
		{
			return false;
		}
		switch (type)
		{
			case RUNELITE:
			case RUNELITE_OVERLAY:
			case RUNELITE_OVERLAY_CONFIG:
			case RUNELITE_PLAYER:
			case RUNELITE_INFOBOX:
			case RUNELITE_WIDGET:
			case RUNELITE_HIGH_PRIORITY:
			case RUNELITE_LOW_PRIORITY:
				return true;
			default:
				return false;
		}
	}

	private static long computeFingerprint(boolean shift, int len, MenuEntry top, int addedCount)
	{
		long h = shift ? 1L : 0L;
		h = h * 31L + len;
		h = h * 31L + addedCount;
		if (top != null)
		{
			h = h * 31L + Objects.hashCode(top.getOption());
			h = h * 31L + Objects.hashCode(top.getTarget());
			h = h * 31L + Objects.hashCode(top.getType());
			h = h * 31L + top.getIdentifier();
			Widget w = top.getWidget();
			h = h * 31L + (w != null ? w.getItemId() : -1);
		}
		return h;
	}

	private static String stripTags(String raw)
	{
		if (raw == null || raw.isEmpty())
		{
			return "";
		}
		return raw.indexOf('<') == -1 ? raw : Text.removeTags(raw);
	}

	private static String swapKey(MenuChange.TargetKind kind, String targetKey, MenuChange.ChangeType type)
	{
		return "swap:" + kind.name() + ":" + targetKey.toLowerCase(Locale.ROOT) + ":" + type.name();
	}

	private static String hideKey(MenuChange.TargetKind kind, String targetKey, String option)
	{
		return "hide:" + kind.name() + ":" + targetKey.toLowerCase(Locale.ROOT) + ":" + option.toLowerCase(Locale.ROOT);
	}

	private static String renameKey(MenuChange.TargetKind kind, String targetKey, String origOption)
	{
		return "rename:" + kind.name() + ":" + targetKey.toLowerCase(Locale.ROOT) + ":" + origOption.toLowerCase(Locale.ROOT);
	}
}
