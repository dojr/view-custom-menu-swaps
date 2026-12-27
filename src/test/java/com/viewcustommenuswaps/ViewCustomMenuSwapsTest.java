package com.viewcustommenuswaps;

import com.google.gson.Gson;
import com.google.inject.Guice;
import com.google.inject.Injector;
import com.google.inject.Singleton;
import java.awt.Component;
import java.awt.Container;
import java.awt.image.BufferedImage;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import net.runelite.api.Client;
import net.runelite.api.EntityOps;
import net.runelite.api.GameState;
import net.runelite.api.ItemComposition;
import net.runelite.api.KeyCode;
import net.runelite.api.Menu;
import net.runelite.api.MenuAction;
import net.runelite.api.MenuEntry;
import net.runelite.api.NPCComposition;
import net.runelite.api.ObjectComposition;
import net.runelite.api.ParamID;
import net.runelite.api.WorldType;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.MenuEntryAdded;
import net.runelite.api.events.MenuOpened;
import net.runelite.api.events.PostMenuSort;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.events.ConfigChanged;
import net.runelite.client.events.PluginChanged;
import net.runelite.client.events.ProfileChanged;
import net.runelite.client.game.ItemManager;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginManager;
import net.runelite.client.ui.ClientToolbar;
import net.runelite.client.ui.DynamicGridLayout;
import net.runelite.client.util.AsyncBufferedImage;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Before;
import org.junit.Test;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.atMost;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Drives the real panel, tracker, config collector, and plugin with only the RuneLite client mocked.
 */
public class ViewCustomMenuSwapsTest
{
	private static final int COPPER_ORE = 436;
	private static final int IRON_ORE = 440;
	private static final int DRAGON_DAGGER = 1215;
	private static final int RING_OF_DUELING = 2552;
	private static final int BANK_BOOTH_OBJECT_ID = 10583;
	private static final int BANKER_NPC_ID = 1613;

	private static class FakeClientThread extends ClientThread
	{
		private final Queue<BooleanSupplier> queue = new ArrayDeque<>();

		@Override
		public void invoke(Runnable r)
		{
			invokeLater(r);
		}

		@Override
		public void invoke(BooleanSupplier r)
		{
			invokeLater(r);
		}

		@Override
		public void invokeLater(Runnable r)
		{
			invokeLater(() ->
			{
				r.run();
				return true;
			});
		}

		@Override
		public void invokeLater(BooleanSupplier r)
		{
			queue.add(r);
		}

		void runFrame()
		{
			for (int i = queue.size(); i > 0; i--)
			{
				BooleanSupplier r = queue.remove();
				if (!r.getAsBoolean())
				{
					queue.add(r);
				}
			}
		}
	}

	private final Map<Integer, String> itemNames = new HashMap<>();
	private final Map<String, String> config = new HashMap<>();
	private final Map<String, List<String>> configKeys = new HashMap<>();
	private final List<Plugin> plugins = new ArrayList<>();
	private final FakeClientThread clientThread = new FakeClientThread();
	private final Client client = mock(Client.class);
	private final ItemManager itemManager = mock(ItemManager.class);
	private final ConfigManager configManager = mock(ConfigManager.class);
	private final PluginManager pluginManager = mock(PluginManager.class);
	private final EventBus eventBus = new EventBus();
	private final Gson gson = new Gson();

	private boolean freeWorld;
	private Injector injector;
	private ViewCustomMenuSwapsPanel panel;

	@Before
	public void before() throws Exception
	{
		itemNames.put(COPPER_ORE, "Copper ore");
		itemNames.put(IRON_ORE, "Iron ore");
		itemNames.put(DRAGON_DAGGER, "Dragon dagger");
		itemNames.put(RING_OF_DUELING, "Ring of dueling(8)");

		when(client.getGameState()).thenReturn(GameState.LOGGED_IN);
		when(client.getWorldType()).thenAnswer(
			i -> freeWorld ? EnumSet.noneOf(WorldType.class) : EnumSet.of(WorldType.MEMBERS));
		when(pluginManager.getPlugins()).thenAnswer(i -> plugins);

		when(itemManager.getItemComposition(anyInt())).thenAnswer(i ->
		{
			ItemComposition composition = mock(ItemComposition.class);
			int itemId = i.getArgument(0);
			when(composition.getId()).thenReturn(itemId);
			boolean members = itemId == DRAGON_DAGGER || itemId == RING_OF_DUELING;
			String name = itemNames.getOrDefault(itemId, "Item " + itemId);
			when(composition.getName()).thenReturn(name + (members && freeWorld ? " (Members)" : ""));
			when(composition.getMembersName()).thenReturn(name);
			when(composition.getShiftClickActionIndex()).thenReturn(-1);
			if (itemId == RING_OF_DUELING)
			{
				when(composition.getInventoryActions()).thenReturn(new String[]{null,
					freeWorld ? null : "Wear", freeWorld ? null : "Rub", null, "Drop"});
				when(composition.getSubops()).thenReturn(new String[][]{null, null,
					freeWorld ? null : new String[]{"Castle Wars", "Ferox Enclave"}});
				when(composition.getStringValue(ParamID.OC_ITEM_OP1)).thenReturn("PvP Arena");
				when(composition.getStringValue(ParamID.OC_ITEM_OP2)).thenReturn("Castle Wars");
				when(composition.getStringValue(ParamID.OC_ITEM_OP1_SUBOP1)).thenReturn("Ferox Enclave");
			}
			else
			{
				when(composition.getInventoryActions()).thenReturn(new String[]{null,
					members && !freeWorld ? "Wield" : null, null, null, "Drop"});
			}
			return composition;
		});

		ObjectComposition bankBooth = mock(ObjectComposition.class);
		when(bankBooth.getId()).thenReturn(BANK_BOOTH_OBJECT_ID);
		when(bankBooth.getName()).thenReturn("Bank booth");
		when(bankBooth.getActions()).thenReturn(new String[]{"Bank", "Collect", null, null, null});
		EntityOps boothOps = mock(EntityOps.class);
		when(boothOps.getOp(0)).thenReturn("Bank");
		when(boothOps.getOp(1)).thenReturn("Collect");
		when(bankBooth.getOps()).thenReturn(boothOps);
		when(client.getObjectDefinition(BANK_BOOTH_OBJECT_ID)).thenReturn(bankBooth);

		NPCComposition banker = mock(NPCComposition.class);
		when(banker.getId()).thenReturn(BANKER_NPC_ID);
		when(banker.getName()).thenReturn("Banker");
		when(banker.getActions()).thenReturn(new String[]{"Talk-to", null, "Bank", "Collect", null});
		when(client.getNpcDefinition(BANKER_NPC_ID)).thenReturn(banker);

		when(itemManager.getImage(anyInt())).thenAnswer(
			i -> new AsyncBufferedImage(clientThread, 36, 32, BufferedImage.TYPE_INT_ARGB));
		when(configManager.getConfiguration(anyString(), anyString()))
			.thenAnswer(i -> config.get(i.getArgument(0) + "." + i.getArgument(1)));
		when(configManager.getConfigurationKeys(anyString()))
			.thenAnswer(i -> configKeys.getOrDefault(i.getArgument(0), List.of()));

		injector = Guice.createInjector(binder ->
		{
			binder.bind(Client.class).toInstance(client);
			binder.bind(ClientThread.class).toInstance(clientThread);
			binder.bind(ItemManager.class).toInstance(itemManager);
			binder.bind(ConfigManager.class).toInstance(configManager);
			binder.bind(PluginManager.class).toInstance(pluginManager);
			binder.bind(ClientToolbar.class).toInstance(mock(ClientToolbar.class));
			binder.bind(EventBus.class).toInstance(eventBus);
			binder.bind(Gson.class).toInstance(gson);
			binder.bind(ViewCustomMenuSwapsPanel.class).in(Singleton.class);
		});
		SwingUtilities.invokeAndWait(() -> panel = injector.getInstance(ViewCustomMenuSwapsPanel.class));
		panel.refreshTimer.setInitialDelay(0);
	}

	@Test
	public void collectsAllMesCustomSwapCategoriesAndHides() throws Exception
	{
		Plugin mes = registerPlugin("Menu Entry Swapper", true);
		disableAllDefaultMesBuiltIns();

		// Inventory left-click + shift-click
		configKeys.put("menuentryswapper.item_", List.of(
			"menuentryswapper.item_" + COPPER_ORE,
			"menuentryswapper.item_" + DRAGON_DAGGER,
			"menuentryswapper.item_" + RING_OF_DUELING));
		config.put("menuentryswapper.item_" + COPPER_ORE, "4");
		config.put("menuentryswapper.item_" + DRAGON_DAGGER, "-1");
		config.put("menuentryswapper.item_" + RING_OF_DUELING, String.valueOf("Ferox Enclave".hashCode()));

		configKeys.put("shiftclick.item_", List.of("shiftclick.item_" + IRON_ORE));
		config.put("shiftclick.item_" + IRON_ORE, "4");

		// Worn item left-click (Castle Wars = op 3)
		configKeys.put("menuentryswapper.wornitem_", List.of("menuentryswapper.wornitem_" + RING_OF_DUELING));
		config.put("menuentryswapper.wornitem_" + RING_OF_DUELING, "3");

		// Object left-click (Collect = 1) + shift-click (Walk here = -1)
		configKeys.put("menuentryswapper.object_", List.of(
			"menuentryswapper.object_" + BANK_BOOTH_OBJECT_ID,
			"menuentryswapper.object_shift_" + BANK_BOOTH_OBJECT_ID));
		configKeys.put("menuentryswapper.object_shift_", List.of(
			"menuentryswapper.object_shift_" + BANK_BOOTH_OBJECT_ID));
		config.put("menuentryswapper.object_" + BANK_BOOTH_OBJECT_ID, "1");
		config.put("menuentryswapper.object_shift_" + BANK_BOOTH_OBJECT_ID, "-1");

		// NPC left-click (Bank = 2)
		configKeys.put("menuentryswapper.npc_", List.of("menuentryswapper.npc_" + BANKER_NPC_ID));
		config.put("menuentryswapper.npc_" + BANKER_NPC_ID, "2");

		// Built-in hide dead NPC menus
		config.put("menuentryswapper.removeDeadNpcMenus", "true");

		ViewCustomMenuSwapsPlugin plugin = startPlugin();
		openPanel();

		List<String> displayed = rows();
		assertTrue(displayed.contains("Menu Entry Swapper"));
		assertTrue(displayed.contains("Copper ore: Use -> Drop"));
		assertTrue(displayed.contains("Dragon dagger: Wield -> Use"));
		assertTrue(displayed.contains("Ring of dueling(8): Wear -> Ferox Enclave"));
		assertTrue(displayed.contains("Iron ore: Shift: Use -> Drop"));
		assertTrue(displayed.contains("Ring of dueling(8): Worn · Remove -> Castle Wars"));
		assertTrue(displayed.contains("Bank booth: Object · Bank -> Collect"));
		assertTrue(displayed.contains("Bank booth: Object · Shift: Bank -> Walk here"));
		assertTrue(displayed.contains("Banker: NPC · Talk-to -> Bank"));
		assertTrue(displayed.contains("Dead NPCs: NPC · Hide All options (Built-in)"));

		// Turning off left-click customization removes left-click item/worn swaps on ConfigChanged
		config.put("menuentryswapper.leftClickCustomization", "false");
		ConfigChanged changed = new ConfigChanged();
		changed.setGroup("menuentryswapper");
		changed.setKey("leftClickCustomization");
		plugin.onConfigChanged(changed);
		settle();

		List<String> afterDisable = rows();
		assertFalse(afterDisable.contains("Copper ore: Use -> Drop"));
		assertFalse(afterDisable.contains("Ring of dueling(8): Worn · Remove -> Castle Wars"));
		assertTrue(afterDisable.contains("Banker: NPC · Talk-to -> Bank"));

		// Disabling MES removes all MES rows
		when(pluginManager.isPluginActive(mes)).thenReturn(false);
		plugin.onPluginChanged(new PluginChanged(mes, false));
		settle();
		assertEquals(List.of("No changes found"), rows());
	}

	@Test
	public void collectsCustomMenuSwapsRegionMenuSwapsDropListsAndGroundItems() throws Exception
	{
		registerPlugin("Custom Menu Swaps", true);
		config.put("hotkeyablemenuswaps.customSwaps", "# comment\nattack, bloodveld*\n");
		config.put("hotkeyablemenuswaps.customShiftSwaps", "bank, banker\n");
		config.put("hotkeyablemenuswaps.customHides", "talk-to, man\n");
		config.put("hotkeyablemenuswaps.hotkey1Swaps", "withdraw-all, shark\n");

		registerPlugin("Region Menu Swaps", true);
		config.put("regionmenuswaps.profiles",
			"[{\"name\":\"TOA\",\"global\":false,\"regions\":[14160],\"swaps\":\"enter, entry\",\"shiftSwaps\":\"\",\"hides\":\"examine, *\",\"enabled\":true},"
			+ "{\"name\":\"Disabled\",\"global\":true,\"regions\":[],\"swaps\":\"drop, *\",\"shiftSwaps\":\"\",\"hides\":\"\",\"enabled\":false}]");

		registerPlugin("Drop Lists", true);
		config.put("drop-lists.paused", "false");
		config.put("drop-lists.lists",
			"[{\"name\":\"Mining\",\"itemIds\":[" + COPPER_ORE + "],\"enabled\":true},"
			+ "{\"name\":\"Off\",\"itemIds\":[" + IRON_ORE + "],\"enabled\":false}]");

		registerPlugin("Ground Items", true);
		config.put("grounditems.deprioritizeHiddenItems", "true");
		config.put("grounditems.hiddenItems", "Bones, Ashes");

		startPlugin();
		openPanel();

		List<String> allByPlugin = rows();
		assertTrue(allByPlugin.contains("Custom Menu Swaps"));
		assertTrue(allByPlugin.contains("bloodveld*: -> attack"));
		assertTrue(allByPlugin.contains("banker: Shift: -> bank"));
		assertTrue(allByPlugin.contains("man: Hide talk-to"));
		assertTrue(allByPlugin.contains("shark: Hotkey 1: -> withdraw-all"));

		assertTrue(allByPlugin.contains("Drop Lists"));
		assertTrue(allByPlugin.contains("Copper ore: Use -> Drop (Mining)"));
		assertFalse(allByPlugin.contains("Iron ore: Use -> Drop (Off)"));

		assertTrue(allByPlugin.contains("Ground Items"));
		assertTrue(allByPlugin.contains("Bones: Ground · Deprioritize Take (Hidden items)"));
		assertTrue(allByPlugin.contains("Ashes: Ground · Deprioritize Take (Hidden items)"));

		assertTrue(allByPlugin.contains("Region Menu Swaps"));
		assertTrue(allByPlugin.contains("entry: -> enter (TOA)"));
		assertTrue(allByPlugin.contains("*: Hide examine (TOA)"));

		// Filter By Plugin -> Drop Lists only
		onEdt(() -> panel.selectPluginFilter("Drop Lists"));
		assertEquals(List.of("Drop Lists", "Copper ore: Use -> Drop (Mining)"), rows());

		// Switch to By Change tab and filter to All Hidden
		onEdt(() ->
		{
			panel.selectTab(ViewCustomMenuSwapsPanel.ViewTab.BY_CHANGE);
			panel.selectChangeFilter(ViewCustomMenuSwapsPanel.FILTER_ALL_HIDDEN);
		});
		List<String> hiddenRows = rows();
		assertTrue(hiddenRows.contains("Hide: Examine"));
		assertTrue(hiddenRows.contains("*: Hide examine (TOA) · Region Menu Swaps"));
		assertTrue(hiddenRows.contains("Hide: Talk-to"));
		assertTrue(hiddenRows.contains("man: Hide talk-to · Custom Menu Swaps"));
		assertTrue(hiddenRows.contains("Deprioritize: Take"));
		assertFalse(hiddenRows.stream().anyMatch(s -> s.contains("Copper ore")));

		// Filter By Change -> specific action "swap:drop"
		onEdt(() -> panel.selectChangeFilter("swap:drop"));
		assertEquals(List.of(
			"Swap -> Drop",
			"Copper ore: Use -> Drop (Mining) · Drop Lists"), rows());
	}

	@Test
	public void observesLiveSwapsHidesAndRenamesFromOtherPluginsAndDeduplicatesKnownRules() throws Exception
	{
		registerPlugin("Custom Menu Swaps", true);
		config.put("hotkeyablemenuswaps.customHides", "talk-to, guard");

		ViewCustomMenuSwapsPlugin plugin = startPlugin();
		openPanel();

		// Vanilla inventory item hover -> no change
		hoverInventoryItem(COPPER_ORE, "Use", "Use");
		assertEquals(List.of("Custom Menu Swaps", "guard: Hide talk-to"), rows());

		// Native OSRS Shift-drop (preSort already has Drop at top) -> not flagged
		when(client.isKeyPressed(KeyCode.KC_SHIFT)).thenReturn(true);
		hoverInventoryItem(DRAGON_DAGGER, "Drop", "Drop");
		when(client.isKeyPressed(KeyCode.KC_SHIFT)).thenReturn(false);
		assertEquals(List.of("Custom Menu Swaps", "guard: Hide talk-to"), rows());

		// Another plugin swaps Dragon dagger left-click to Sharpen
		hoverInventoryItem(DRAGON_DAGGER, "Wield", "<col=ff9040>Sharpen");
		assertTrue(rows().contains("Other plugins"));
		assertTrue(rows().contains("Dragon dagger: Wield -> Sharpen (Observed)"));

		// Another plugin hides "Pickpocket" on an NPC during PostMenuSort
		MenuEntryAdded addedTalk = addedEntry("Talk-to", "Master Farmer", MenuAction.NPC_FIRST_OPTION, 50);
		MenuEntryAdded addedPick = addedEntry("Pickpocket", "Master Farmer", MenuAction.NPC_THIRD_OPTION, 50);
		MenuEntry keptTalk = entry("Talk-to", "Master Farmer", MenuAction.NPC_FIRST_OPTION, 50);
		simulateMenuFrame(List.of(addedTalk, addedPick), new MenuEntry[]{keptTalk});
		assertTrue(rows().contains("Master Farmer: NPC · Hide Pickpocket (Observed)"));

		// Known Custom Menu Swaps hide ("talk-to, guard") is NOT duplicated under Other plugins
		MenuEntryAdded guardTalk = addedEntry("Talk-to", "Guard", MenuAction.NPC_FIRST_OPTION, 99);
		MenuEntryAdded guardAttack = addedEntry("Attack", "Guard", MenuAction.NPC_SECOND_OPTION, 99);
		MenuEntry keptGuardAttack = entry("Attack", "Guard", MenuAction.NPC_SECOND_OPTION, 99);
		simulateMenuFrame(List.of(guardTalk, guardAttack), new MenuEntry[]{keptGuardAttack});
		assertFalse(rows().stream().anyMatch(s -> s.contains("Guard: NPC · Hide Talk-to")));

		// MenuOpened hide (e.g. a plugin removing an entry on right-click open)
		MenuEntry openTrade = entry("Trade", "Shopkeeper", MenuAction.NPC_THIRD_OPTION, 77);
		MenuEntry openTalk = entry("Talk-to", "Shopkeeper", MenuAction.NPC_FIRST_OPTION, 77);
		MenuOpened opened = new MenuOpened();
		opened.setMenuEntries(new MenuEntry[]{openTrade, openTalk});
		MenuChangeTracker tracker = injector.getInstance(MenuChangeTracker.class);
		tracker.onMenuOpenedBefore(opened);
		opened.setMenuEntries(new MenuEntry[]{openTalk});
		tracker.onMenuOpenedAfter(opened);
		settle();
		assertTrue(rows().contains("Shopkeeper: NPC · Hide Trade (Observed)"));

		// PluginChanged clears observed entries
		plugin.onPluginChanged(new PluginChanged(mock(Plugin.class), false));
		settle();
		assertEquals(List.of("Custom Menu Swaps", "guard: Hide talk-to"), rows());
	}

	@Test
	public void searchAndProfileResetWorkAcrossTabs() throws Exception
	{
		registerPlugin("Menu Entry Swapper", true);
		disableAllDefaultMesBuiltIns();
		configKeys.put("menuentryswapper.item_", List.of("menuentryswapper.item_" + COPPER_ORE));
		config.put("menuentryswapper.item_" + COPPER_ORE, "4");

		ViewCustomMenuSwapsPlugin plugin = startPlugin();
		openPanel();
		hoverInventoryItem(DRAGON_DAGGER, "Wield", "Sharpen");

		onEdt(() -> searchField().setText(" DAGGER "));
		assertEquals(List.of(
			"Other plugins",
			"Dragon dagger: Wield -> Sharpen (Observed)"), rows());

		// Switch to By Change tab with search still active
		onEdt(() -> panel.selectTab(ViewCustomMenuSwapsPanel.ViewTab.BY_CHANGE));
		assertEquals(List.of(
			"Swap -> Sharpen",
			"Dragon dagger: Wield -> Sharpen (Observed) · Other plugins"), rows());

		// Profile change clears search and observed items
		plugin.onProfileChanged(new ProfileChanged());
		settle();
		assertEquals("", searchField().getText());
		assertEquals(List.of(
			"Swap -> Drop",
			"Copper ore: Use -> Drop · Menu Entry Swapper"), rows());
	}

	@Test
	public void changingWorldTypeUpdatesItemActions() throws Exception
	{
		ViewCustomMenuSwapsPlugin plugin = startPlugin();
		openPanel();

		freeWorld = true;
		hoverInventoryItem(DRAGON_DAGGER, "Use", "Use");
		assertEquals(List.of("No changes found"), rows());

		freeWorld = false;
		GameStateChanged loggedIn = new GameStateChanged();
		loggedIn.setGameState(GameState.LOGGED_IN);
		plugin.onGameStateChanged(loggedIn);
		settle();

		hoverInventoryItem(DRAGON_DAGGER, "Wield", "Wield");
		assertEquals(List.of("No changes found"), rows());
	}

	@Test
	public void waitsForClientToStartBeforeLoadingItems() throws Exception
	{
		registerPlugin("Menu Entry Swapper", true);
		disableAllDefaultMesBuiltIns();
		configKeys.put("menuentryswapper.item_", List.of("menuentryswapper.item_" + COPPER_ORE));
		config.put("menuentryswapper.item_" + COPPER_ORE, "4");
		when(client.getGameState()).thenReturn(GameState.STARTING);

		startPlugin();
		openPanel();
		assertEquals(List.of(), rows());

		when(client.getGameState()).thenReturn(GameState.LOGIN_SCREEN);
		settle();
		assertEquals(List.of("Menu Entry Swapper", "Copper ore: Use -> Drop"), rows());
	}

	@Test
	public void iconsAreOnlyLoadedWhenShown() throws Exception
	{
		registerPlugin("Menu Entry Swapper", true);
		disableAllDefaultMesBuiltIns();
		List<String> keys = new ArrayList<>();
		for (int i = 0; i < 100; i++)
		{
			int id = 1000 + i;
			itemNames.put(id, String.format("Item %03d", i));
			keys.add("menuentryswapper.item_" + id);
			config.put("menuentryswapper.item_" + id, "4");
		}
		configKeys.put("menuentryswapper.item_", keys);

		startPlugin();
		openPanel();

		onEdt(() ->
		{
			panel.setSize(225, 400);
			layOut(panel);
			panel.paint(new BufferedImage(225, 400, BufferedImage.TYPE_INT_ARGB).createGraphics());
		});
		verify(itemManager, atLeast(5)).getImage(anyInt());
		verify(itemManager, atMost(20)).getImage(anyInt());
	}

	@Test
	public void resolvesPackedObjectSubopsWornSubopsUiWidgetOpsAndCaseMergedByChange() throws Exception
	{
		registerPlugin("Menu Entry Swapper", true);
		disableAllDefaultMesBuiltIns();
		registerPlugin("Custom Menu Swaps", true);

		// Worn item subop hashCode (Ring of dueling -> Ferox Enclave via OC_ITEM_OP1_SUBOP1)
		configKeys.put("menuentryswapper.wornitem_", List.of("menuentryswapper.wornitem_" + RING_OF_DUELING));
		config.put("menuentryswapper.wornitem_" + RING_OF_DUELING, String.valueOf("Ferox Enclave".hashCode()));

		// Packed object subop: opIdx = 0, subId = 1 -> ((1 + 1) << 8) | 0 = 512
		EntityOps boothSubOps = mock(EntityOps.class);
		when(boothSubOps.getOp(1)).thenReturn("Vault");
		when(client.getObjectDefinition(BANK_BOOTH_OBJECT_ID).getOps().getSubOps(0)).thenReturn(boothSubOps);
		configKeys.put("menuentryswapper.object_", List.of("menuentryswapper.object_" + BANK_BOOTH_OBJECT_ID));
		config.put("menuentryswapper.object_" + BANK_BOOTH_OBJECT_ID, String.valueOf((2 << 8) | 0));

		// UI swap on Bank items component (786444) for Copper ore -> op 5
		int bankItemsComponent = InterfaceID.Bankmain.ITEMS;
		configKeys.put("menuentryswapper.ui_", List.of("menuentryswapper.ui_" + bankItemsComponent + "_" + COPPER_ORE));
		config.put("menuentryswapper.ui_" + bankItemsComponent + "_" + COPPER_ORE, "5");

		// MES Drop + Custom Menu Swaps lowercase "drop" should merge under Swap -> Drop
		configKeys.put("menuentryswapper.item_", List.of("menuentryswapper.item_" + IRON_ORE));
		config.put("menuentryswapper.item_" + IRON_ORE, "4");
		config.put("hotkeyablemenuswaps.customSwaps", "drop, willow logs");

		startPlugin();
		openPanel();

		List<String> initial = rows();
		assertTrue(initial.contains("Ring of dueling(8): Worn · Remove -> Ferox Enclave"));
		assertTrue(initial.contains("Bank booth: Object · Bank -> Vault"));
		assertTrue(initial.contains("Copper ore: Bank · -> Option 5"));

		// Observing a bank widget menu entry teaches op 5 = "Withdraw-All"
		Widget bankWidget = mock(Widget.class);
		when(bankWidget.getId()).thenReturn(bankItemsComponent);
		when(bankWidget.getItemId()).thenReturn(COPPER_ORE);
		MenuEntry bankEntry = mock(MenuEntry.class);
		when(bankEntry.getOption()).thenReturn("Withdraw-All");
		when(bankEntry.getTarget()).thenReturn("Copper ore");
		when(bankEntry.getType()).thenReturn(MenuAction.CC_OP);
		when(bankEntry.getIdentifier()).thenReturn(5);
		when(bankEntry.getWidget()).thenReturn(bankWidget);
		simulateMenuFrame(List.of(new MenuEntryAdded(bankEntry)), new MenuEntry[]{bankEntry});
		assertTrue(rows().contains("Copper ore: Bank · -> Withdraw-All"));

		// By Change tab merges "Drop" and "drop" under one heading "Swap -> Drop"
		onEdt(() ->
		{
			panel.selectTab(ViewCustomMenuSwapsPanel.ViewTab.BY_CHANGE);
			panel.selectChangeFilter("swap:drop");
		});
		assertEquals(List.of(
			"Swap -> Drop",
			"Iron ore: Use -> Drop · Menu Entry Swapper",
			"willow logs: -> drop · Custom Menu Swaps"), rows());
	}

	@Test
	public void observesWalkHereSwapsRenamesAndIgnoresSubmenuMoves() throws Exception
	{
		startPlugin();
		openPanel();

		// Object swapped to Walk here
		MenuEntryAdded portalEnter = addedEntry("Enter", "Portal", MenuAction.GAME_OBJECT_FIRST_OPTION, 100);
		MenuEntry walkHere = entry("Walk here", "", MenuAction.WALK, 0);
		MenuEntry deprioritizedEnter = entry("Enter", "Portal", MenuAction.GAME_OBJECT_FIRST_OPTION, 100);
		simulateMenuFrame(List.of(portalEnter), new MenuEntry[]{deprioritizedEnter, walkHere});
		assertTrue(rows().contains("Portal: Object · Enter -> Walk here (Observed)"));

		// Entry renamed in place (same type + id, new option text)
		MenuEntryAdded origTele = addedEntry("Rub", "Amulet of glory", MenuAction.CC_OP, 2);
		MenuEntry renamedTele = entry("Edgeville", "Amulet of glory", MenuAction.CC_OP, 2);
		simulateMenuFrame(List.of(origTele), new MenuEntry[]{renamedTele});
		assertTrue(rows().contains("Amulet of glory: UI · Rename: Rub -> Edgeville (Observed)"));

		// Entry moved into a submenu must NOT be flagged as hidden
		MenuEntryAdded subTarget = addedEntry("Castle Wars", "Ring of dueling(8)", MenuAction.CC_OP, 3);
		MenuEntry subEntry = entry("Castle Wars", "Ring of dueling(8)", MenuAction.CC_OP, 3);
		Menu subMenu = mock(Menu.class);
		when(subMenu.getMenuEntries()).thenReturn(new MenuEntry[]{subEntry});
		MenuEntry parent = entry("Rub", "Ring of dueling(8)", MenuAction.CC_OP, 2);
		when(parent.getSubMenu()).thenReturn(subMenu);
		simulateMenuFrame(List.of(subTarget), new MenuEntry[]{parent});
		assertFalse(rows().stream().anyMatch(s -> s.contains("Hide Castle Wars")));
	}

	@Test
	public void readsBuiltInSwapsUnderTheKeysMenuEntrySwapperSavesThem() throws Exception
	{
		registerPlugin("Menu Entry Swapper", true);
		disableAllDefaultMesBuiltIns();
		config.put("menuentryswapper.swapHomePortal", "FRIENDS_HOUSE");
		config.put("menuentryswapper.swapKaramjaGloves", "GEM_MINE");
		config.put("menuentryswapper.swapArdougneCloak", "MONASTERY");
		config.put("menuentryswapper.swapRadasBlessing", "MOUNT_KARUULM");
		config.put("menuentryswapper.swapMorytaniaLegs", "ECTOFUNTUS");
		config.put("menuentryswapper.swapDesertAmulet", "NARDAH");
		config.put("menuentryswapper.shopBuy", "BUY_10");
		config.put("menuentryswapper.shopSell", "SELL_50");
		config.put("menuentryswapper.swapGEAbort", "true");
		config.put("menuentryswapper.swapPortalNexus", "true");
		config.put("menuentryswapper.swapPrivate", "true");
		config.put("menuentryswapper.swapTan", "true");

		startPlugin();
		openPanel();

		// Bankers and the other default swaps are switched off, so only these are left
		assertEquals(List.of(
			"Menu Entry Swapper",
			"Ardougne cloak: Wear -> Monastery teleport (Built-in)",
			"Boss instances: Object · Shared -> Private (Built-in)",
			"Desert amulet: Wear -> Nardah (Built-in)",
			"Grand Exchange offers: Built-in · Shift: View offer -> Abort offer",
			"House portal: Object · Enter -> Friend's house (Built-in)",
			"Karamja gloves: Wear -> Gem mine (Built-in)",
			"Morytania legs: Wear -> Ecto teleport (Built-in)",
			"Portal Nexus: Object · -> Teleport Menu (Built-in)",
			"Rada's blessing: Equip -> Mount karuulm (Built-in)",
			"Shop inventory: Built-in · Shift: Value -> Sell 50",
			"Shop items: Built-in · Shift: Value -> Buy 10",
			"Tanning: Built-in · Tan 1 -> Tan All"), rows());
	}

	@Test
	public void hoveringSwappedBankItemsOnlyReadsConfigWhenItLearnsAName() throws Exception
	{
		registerPlugin("Menu Entry Swapper", true);
		disableAllDefaultMesBuiltIns();
		int bankItems = InterfaceID.Bankmain.ITEMS;
		String copperKey = "menuentryswapper.ui_" + bankItems + "_" + COPPER_ORE;
		String daggerKey = "menuentryswapper.ui_" + bankItems + "_" + DRAGON_DAGGER;
		configKeys.put("menuentryswapper.ui_", List.of(copperKey, daggerKey));
		config.put(copperKey, "9");
		config.put(daggerKey, "9");
		startPlugin();
		openPanel();

		// The same op has a different name on each item
		MenuEntry copper = bankEntry("Use", COPPER_ORE, 9);
		MenuEntry dagger = bankEntry("Wield", DRAGON_DAGGER, 9);
		simulateMenuFrame(List.of(new MenuEntryAdded(copper)), new MenuEntry[]{copper});
		simulateMenuFrame(List.of(new MenuEntryAdded(dagger)), new MenuEntry[]{dagger});
		assertEquals(List.of(
			"Menu Entry Swapper",
			"Copper ore: Bank · -> Use",
			"Dragon dagger: Bank · -> Wield"), rows());

		clearInvocations(configManager);
		for (int i = 0; i < 5; i++)
		{
			simulateMenuFrame(List.of(new MenuEntryAdded(copper)), new MenuEntry[]{copper});
			simulateMenuFrame(List.of(new MenuEntryAdded(dagger)), new MenuEntry[]{dagger});
		}
		verify(configManager, never()).getConfigurationKeys(anyString());
	}

	@Test
	public void unchangedMenusAreSkippedButEveryTargetIsStillObserved() throws Exception
	{
		startPlugin();
		openPanel();

		// Both menus look the same from the top: Walk here, with one entry below it
		MenuEntry walkHere = entry("Walk here", "", MenuAction.WALK, 0);
		for (String name : List.of("Portal", "Altar"))
		{
			MenuEntry enter = entry("Enter", name, MenuAction.GAME_OBJECT_FIRST_OPTION, name.length());
			simulateMenuFrame(List.of(new MenuEntryAdded(enter)), new MenuEntry[]{enter, walkHere});
		}
		assertEquals(List.of(
			"Other plugins",
			"Altar: Object · Enter -> Walk here (Observed)",
			"Portal: Object · Enter -> Walk here (Observed)"), rows());

		// The same menu again is not looked up any further
		MenuEntry enter = entry("Enter", "Altar", MenuAction.GAME_OBJECT_FIRST_OPTION, 5);
		simulateMenuFrame(List.of(new MenuEntryAdded(enter)), new MenuEntry[]{enter, walkHere});
		verify(enter, never()).getWidget();
		verify(enter, never()).getNpc();
	}

	@Test
	public void areaLoadsKeepCachedDefinitions() throws Exception
	{
		registerPlugin("Menu Entry Swapper", true);
		ViewCustomMenuSwapsPlugin plugin = startPlugin();
		openPanel();
		GameStateChanged loggedIn = new GameStateChanged();
		loggedIn.setGameState(GameState.LOGGED_IN);
		plugin.onGameStateChanged(loggedIn);
		settle();

		clearInvocations(configManager);
		plugin.onGameStateChanged(loggedIn);
		settle();
		verify(configManager, never()).getConfigurationKeys(anyString());

		freeWorld = true;
		plugin.onGameStateChanged(loggedIn);
		settle();
		verify(configManager, times(1)).getConfigurationKeys("menuentryswapper.item_");
	}

	@Test
	public void playersAreListedTogetherWithoutNames() throws Exception
	{
		registerPlugin("Custom Menu Swaps", true);
		config.put("hotkeyablemenuswaps.customHides", "trade with, bob*");
		ViewCustomMenuSwapsPlugin plugin = startPlugin();
		openPanel();

		// A rule for one player's name is still recognised
		hoverPlayerWithTradeHidden("Bob (level-3)", 1);
		assertEquals(List.of("Custom Menu Swaps", "bob*: Hide trade with"), rows());

		hoverPlayerWithTradeHidden("Zezima (level-126)", 2);
		hoverPlayerWithTradeHidden("Durial (level-90)", 3);
		// An unaffected player doesn't make the row disappear
		MenuEntry trade = entry("Trade with", "Lynx (level-50)", MenuAction.PLAYER_FOURTH_OPTION, 4);
		simulateMenuFrame(List.of(new MenuEntryAdded(trade)), new MenuEntry[]{trade});
		hoverPlayerWithTradeHidden("Bob (level-3)", 1);
		assertEquals(List.of(
			"Custom Menu Swaps",
			"bob*: Hide trade with",
			"Other plugins",
			"Players: Player · Hide Trade with (Observed)"), rows());

		// Changing rules starts over
		ConfigChanged changed = new ConfigChanged();
		changed.setGroup("hotkeyablemenuswaps");
		changed.setKey("customHides");
		plugin.onConfigChanged(changed);
		settle();
		assertEquals(List.of("Custom Menu Swaps", "bob*: Hide trade with"), rows());
	}

	@Test
	public void rapidUpdatesRefreshThePanelOnce() throws Exception
	{
		ViewCustomMenuSwapsPlugin plugin = startPlugin();
		openPanel();
		panel.refreshTimer.setInitialDelay(ViewCustomMenuSwapsPanel.REFRESH_DELAY_MS);
		clearInvocations(client);

		ConfigChanged changed = new ConfigChanged();
		changed.setGroup("menuentryswapper");
		for (int i = 0; i < 20; i++)
		{
			plugin.onConfigChanged(changed);
		}
		settle();
		// Loading changes for the panel checks the game state once
		verify(client, times(1)).getGameState();

		// Nothing is left scheduled once the plugin stops
		plugin.onConfigChanged(changed);
		onEdt(plugin::shutDown);
		assertFalse(panel.refreshTimer.isRunning());
	}

	private void hoverPlayerWithTradeHidden(String name, int id) throws Exception
	{
		MenuEntry follow = entry("Follow", name, MenuAction.PLAYER_THIRD_OPTION, id);
		MenuEntry trade = entry("Trade with", name, MenuAction.PLAYER_FOURTH_OPTION, id);
		simulateMenuFrame(List.of(new MenuEntryAdded(trade), new MenuEntryAdded(follow)), new MenuEntry[]{follow});
	}

	private MenuEntry bankEntry(String option, int itemId, int op)
	{
		Widget widget = mock(Widget.class);
		when(widget.getId()).thenReturn(InterfaceID.Bankmain.ITEMS);
		when(widget.getItemId()).thenReturn(itemId);
		MenuEntry e = entry(option, itemNames.get(itemId), MenuAction.CC_OP, op);
		when(e.getWidget()).thenReturn(widget);
		return e;
	}

	private Plugin registerPlugin(String name, boolean active)
	{
		Plugin plugin = mock(Plugin.class);
		when(plugin.getName()).thenReturn(name);
		when(pluginManager.isPluginActive(plugin)).thenReturn(active);
		plugins.add(plugin);
		return plugin;
	}

	private void disableAllDefaultMesBuiltIns()
	{
		for (String key : List.of(
			"swapBanker", "swapExchange", "swapTravel", "swapTrade", "swapPay",
			"swapAssignment", "swapAdmire", "swapBirdhouseEmpty", "swapChase",
			"swapHelp", "swapQuick", "swapBoxTrap", "swapAbyssTeleport"))
		{
			config.put("menuentryswapper." + key, "false");
		}
		config.put("menuentryswapper.swapFairyRing", "OFF");
		config.put("menuentryswapper.swapHomePortal", "ENTER");
	}

	private ViewCustomMenuSwapsPlugin startPlugin() throws Exception
	{
		ViewCustomMenuSwapsPlugin plugin = new ViewCustomMenuSwapsPlugin()
		{
			{
				injector = ViewCustomMenuSwapsTest.this.injector;
			}
		};
		injector.injectMembers(plugin);
		eventBus.register(plugin);
		onEdt(plugin::startUp);
		return plugin;
	}

	private void openPanel() throws Exception
	{
		onEdt(panel::onActivate);
		settle();
	}

	private void hoverInventoryItem(int itemId, String preSortOption, String finalOption) throws Exception
	{
		Widget widget = mock(Widget.class);
		when(widget.getId()).thenReturn(InterfaceID.Inventory.ITEMS);
		when(widget.getItemId()).thenReturn(itemId);

		MenuEntry pre = mock(MenuEntry.class);
		when(pre.getOption()).thenReturn(preSortOption);
		when(pre.getTarget()).thenReturn(itemNames.getOrDefault(itemId, ""));
		when(pre.getType()).thenReturn(MenuAction.CC_OP);
		when(pre.getWidget()).thenReturn(widget);

		MenuEntry fin = mock(MenuEntry.class);
		when(fin.getOption()).thenReturn(finalOption);
		when(fin.getTarget()).thenReturn(itemNames.getOrDefault(itemId, ""));
		when(fin.getType()).thenReturn(MenuAction.CC_OP);
		when(fin.getWidget()).thenReturn(widget);

		Menu menu = mock(Menu.class);
		when(client.getMenu()).thenReturn(menu);
		MenuChangeTracker tracker = injector.getInstance(MenuChangeTracker.class);

		when(menu.getMenuEntries()).thenReturn(new MenuEntry[]{mock(MenuEntry.class), pre});
		tracker.onPostMenuSortBefore(new PostMenuSort());

		when(menu.getMenuEntries()).thenReturn(new MenuEntry[]{mock(MenuEntry.class), fin});
		tracker.onPostMenuSortAfter(new PostMenuSort());
		settle();
	}

	private void simulateMenuFrame(List<MenuEntryAdded> added, MenuEntry[] finalEntries) throws Exception
	{
		Menu menu = mock(Menu.class);
		when(client.getMenu()).thenReturn(menu);
		MenuChangeTracker tracker = injector.getInstance(MenuChangeTracker.class);

		MenuEntry[] pre = added.stream().map(MenuEntryAdded::getMenuEntry).toArray(MenuEntry[]::new);
		when(menu.getMenuEntries()).thenReturn(pre);
		for (MenuEntryAdded a : added)
		{
			tracker.onMenuEntryAdded(a);
		}
		tracker.onPostMenuSortBefore(new PostMenuSort());

		when(menu.getMenuEntries()).thenReturn(finalEntries);
		tracker.onPostMenuSortAfter(new PostMenuSort());
		settle();
	}

	private static MenuEntryAdded addedEntry(String option, String target, MenuAction type, int id)
	{
		return new MenuEntryAdded(entry(option, target, type, id));
	}

	private static MenuEntry entry(String option, String target, MenuAction type, int id)
	{
		MenuEntry e = mock(MenuEntry.class);
		when(e.getOption()).thenReturn(option);
		when(e.getTarget()).thenReturn(target);
		when(e.getType()).thenReturn(type);
		when(e.getIdentifier()).thenReturn(id);
		return e;
	}

	private JTextField searchField()
	{
		return find(panel, JTextField.class, f -> f.getClientProperty("JTextField.placeholderText") != null);
	}

	private List<String> rows() throws Exception
	{
		List<String> texts = new ArrayList<>();
		onEdt(() ->
		{
			Container rowsPanel = findRowsPanel(panel);
			for (Component row : rowsPanel.getComponents())
			{
				if (row instanceof JLabel)
				{
					texts.add(((JLabel) row).getText());
					continue;
				}
				List<JLabel> labels = new ArrayList<>();
				find((Container) row, JLabel.class, label -> !labels.add(label));
				texts.add(labels.get(0).getText() + ": " + labels.get(1).getText());
			}
		});
		return texts;
	}

	private static Container findRowsPanel(Container root)
	{
		List<JPanel> panels = new ArrayList<>();
		find(root, JPanel.class, p ->
		{
			if (p.getLayout() instanceof DynamicGridLayout && p.getBackground() != null
				&& p.getParent() != null && p.getParent().getLayout() instanceof java.awt.BorderLayout)
			{
				panels.add(p);
			}
			return false;
		});
		return panels.get(panels.size() - 1);
	}

	private void settle() throws Exception
	{
		for (int i = 0; i < 5; i++)
		{
			clientThread.runFrame();
			onEdt(() -> {});
			while (panel.refreshTimer.isRunning())
			{
				Thread.sleep(1);
			}
		}
	}

	private static void onEdt(Runnable r) throws Exception
	{
		SwingUtilities.invokeAndWait(r);
	}

	private static void layOut(Container container)
	{
		container.doLayout();
		for (Component child : container.getComponents())
		{
			if (child instanceof Container)
			{
				layOut((Container) child);
			}
		}
	}

	private static <T extends Component> T find(Container container, Class<T> type, Predicate<T> filter)
	{
		for (Component child : container.getComponents())
		{
			if (type.isInstance(child) && filter.test(type.cast(child)))
			{
				return type.cast(child);
			}
			if (child instanceof Container)
			{
				T match = find((Container) child, type, filter);
				if (match != null)
				{
					return match;
				}
			}
		}
		return null;
	}
}
