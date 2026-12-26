package com.viewcustommenuswaps;

import com.google.inject.Guice;
import com.google.inject.Injector;
import com.google.inject.Singleton;
import java.awt.Component;
import java.awt.Container;
import java.awt.image.BufferedImage;
import java.util.ArrayDeque;
import java.util.ArrayList;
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
import net.runelite.api.GameState;
import net.runelite.api.ItemComposition;
import net.runelite.api.KeyCode;
import net.runelite.api.Menu;
import net.runelite.api.MenuAction;
import net.runelite.api.MenuEntry;
import net.runelite.api.events.GameStateChanged;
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
import org.junit.Before;
import org.junit.Test;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.atMost;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Drives the real panel, tracker, and plugin. Only the game client is faked.
 */
public class ViewCustomMenuSwapsTest
{
	private static final int COPPER_ORE = 436;
	private static final int IRON_ORE = 440;
	private static final int DRAGON_DAGGER = 1215;
	private static final int RING_OF_DUELING = 2552;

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
	private final FakeClientThread clientThread = new FakeClientThread();
	private final Client client = mock(Client.class);
	private final ItemManager itemManager = mock(ItemManager.class);
	private final ConfigManager configManager = mock(ConfigManager.class);
	private final PluginManager pluginManager = mock(PluginManager.class);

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
		when(itemManager.getItemComposition(anyInt())).thenAnswer(i ->
		{
			ItemComposition composition = mock(ItemComposition.class);
			int itemId = i.getArgument(0);
			when(composition.getId()).thenReturn(itemId);
			boolean members = itemId == DRAGON_DAGGER || itemId == RING_OF_DUELING;
			String name = itemNames.getOrDefault(itemId, "Item " + itemId);
			when(composition.getName()).thenReturn(name + (members && freeWorld ? " (Members)" : ""));
			when(composition.getMembersName()).thenReturn(name);
			if (itemId == RING_OF_DUELING)
			{
				when(composition.getInventoryActions()).thenReturn(new String[]{null,
					freeWorld ? null : "Wear", freeWorld ? null : "Rub", null, "Drop"});
				when(composition.getSubops()).thenReturn(new String[][]{null, null,
					freeWorld ? null : new String[]{"Castle Wars", "Ferox Enclave"}});
			}
			else
			{
				when(composition.getInventoryActions()).thenReturn(new String[]{null,
					members && !freeWorld ? "Wield" : null, null, null, "Drop"});
			}
			return composition;
		});
		when(itemManager.getImage(anyInt())).thenAnswer(
			i -> new AsyncBufferedImage(clientThread, 36, 32, BufferedImage.TYPE_INT_ARGB));
		when(configManager.getConfiguration(anyString(), anyString()))
			.thenAnswer(i -> config.get(i.<String>getArgument(1)));

		injector = Guice.createInjector(binder ->
		{
			binder.bind(Client.class).toInstance(client);
			binder.bind(ClientThread.class).toInstance(clientThread);
			binder.bind(ItemManager.class).toInstance(itemManager);
			binder.bind(ConfigManager.class).toInstance(configManager);
			binder.bind(PluginManager.class).toInstance(pluginManager);
			binder.bind(ClientToolbar.class).toInstance(mock(ClientToolbar.class));
			binder.bind(EventBus.class).toInstance(mock(EventBus.class));
			binder.bind(ViewCustomMenuSwapsPanel.class).in(Singleton.class);
		});
		SwingUtilities.invokeAndWait(() -> panel = injector.getInstance(ViewCustomMenuSwapsPanel.class));
	}

	@Test
	public void listsMenuEntrySwapperChangesFromSettings() throws Exception
	{
		Plugin swapper = mockSwapperPlugin(true);
		when(configManager.getConfigurationKeys("menuentryswapper.item_")).thenReturn(List.of(
			"menuentryswapper.item_" + COPPER_ORE,
			"menuentryswapper.item_" + DRAGON_DAGGER,
			"menuentryswapper.item_" + RING_OF_DUELING));
		config.put("item_" + COPPER_ORE, "4");
		config.put("item_" + DRAGON_DAGGER, "-1");
		config.put("item_" + RING_OF_DUELING, String.valueOf("Ferox Enclave".hashCode()));

		ViewCustomMenuSwapsPlugin plugin = startPlugin();
		openPanel();
		assertEquals(List.of(
			"Menu Entry Swapper",
			"Copper ore: Use -> Drop",
			"Dragon dagger: Wield -> Use",
			"Ring of dueling(8): Wear -> Ferox Enclave"), rows());

		// Turning off left-click customization clears MES entries on ConfigChanged
		config.put("leftClickCustomization", "false");
		ConfigChanged changed = new ConfigChanged();
		changed.setGroup("menuentryswapper");
		changed.setKey("leftClickCustomization");
		plugin.onConfigChanged(changed);
		settle();
		assertEquals(List.of("No changes found"), rows());

		// Re-enabling left-click customization and disabling the swapper plugin
		config.put("leftClickCustomization", "true");
		when(pluginManager.isPluginActive(swapper)).thenReturn(false);
		plugin.onConfigChanged(changed);
		settle();
		assertEquals(List.of("No changes found"), rows());
	}

	@Test
	public void recordsOtherPluginsWhileHovering() throws Exception
	{
		ViewCustomMenuSwapsPlugin plugin = startPlugin();
		openPanel();

		hover(COPPER_ORE, "Use");
		hover(DRAGON_DAGGER, "Wield");
		assertEquals(List.of("No changes found"), rows());

		// Shift changes the click for that moment only
		when(client.isKeyPressed(KeyCode.KC_SHIFT)).thenReturn(true);
		hover(DRAGON_DAGGER, "Drop");
		when(client.isKeyPressed(KeyCode.KC_SHIFT)).thenReturn(false);
		assertEquals(List.of("No changes found"), rows());

		hover(DRAGON_DAGGER, "<col=ff9040>Sharpen");
		assertEquals(List.of("Other plugins", "Dragon dagger: Wield -> Sharpen"), rows());

		hover(IRON_ORE, "Drop");
		assertEquals(List.of(
			"Other plugins",
			"Dragon dagger: Wield -> Sharpen",
			"Iron ore: Use -> Drop"), rows());

		// Reverting back removes the entry
		hover(DRAGON_DAGGER, "Wield");
		assertEquals(List.of("Other plugins", "Iron ore: Use -> Drop"), rows());

		// PluginChanged forgets seen hover changes
		plugin.onPluginChanged(new PluginChanged(mock(Plugin.class), false));
		settle();
		assertEquals(List.of("No changes found"), rows());
	}

	@Test
	public void searchFiltersRowsAndPersistsAcrossUpdates() throws Exception
	{
		mockSwapperPlugin(true);
		when(configManager.getConfigurationKeys("menuentryswapper.item_"))
			.thenReturn(List.of("menuentryswapper.item_" + COPPER_ORE));
		config.put("item_" + COPPER_ORE, "4");

		startPlugin();
		openPanel();
		hover(DRAGON_DAGGER, "Sharpen");
		assertEquals(List.of(
			"Menu Entry Swapper",
			"Copper ore: Use -> Drop",
			"Other plugins",
			"Dragon dagger: Wield -> Sharpen"), rows());

		onEdt(() -> searchField().setText(" DAGGER "));
		assertEquals(List.of("Other plugins", "Dragon dagger: Wield -> Sharpen"), rows());

		// Search persists when something changes
		hover(IRON_ORE, "Drop");
		assertEquals(List.of("Other plugins", "Dragon dagger: Wield -> Sharpen"), rows());

		onEdt(() -> searchField().setText("nonexistent"));
		assertEquals(List.of("Nothing found"), rows());

		onEdt(() -> searchField().setText(""));
		assertEquals(List.of(
			"Menu Entry Swapper",
			"Copper ore: Use -> Drop",
			"Other plugins",
			"Dragon dagger: Wield -> Sharpen",
			"Iron ore: Use -> Drop"), rows());
	}

	@Test
	public void changingWorldTypeUpdatesItemActions() throws Exception
	{
		ViewCustomMenuSwapsPlugin plugin = startPlugin();
		openPanel();

		// Free worlds take away the options of members items
		freeWorld = true;
		hover(DRAGON_DAGGER, "Use");
		assertEquals(List.of("No changes found"), rows());

		freeWorld = false;
		GameStateChanged loggedIn = new GameStateChanged();
		loggedIn.setGameState(GameState.LOGGED_IN);
		plugin.onGameStateChanged(loggedIn);
		settle();

		hover(DRAGON_DAGGER, "Wield");
		assertEquals(List.of("No changes found"), rows());
	}

	@Test
	public void profileChangeResetsSearchAndSeenItems() throws Exception
	{
		ViewCustomMenuSwapsPlugin plugin = startPlugin();
		openPanel();
		hover(IRON_ORE, "Drop");
		onEdt(() -> searchField().setText("iron"));
		assertEquals(List.of("Other plugins", "Iron ore: Use -> Drop"), rows());

		plugin.onProfileChanged(new ProfileChanged());
		settle();
		assertEquals("", searchField().getText());
		assertEquals(List.of("No changes found"), rows());
	}

	@Test
	public void waitsForClientToStartBeforeLoadingItems() throws Exception
	{
		mockSwapperPlugin(true);
		when(configManager.getConfigurationKeys("menuentryswapper.item_"))
			.thenReturn(List.of("menuentryswapper.item_" + COPPER_ORE));
		config.put("item_" + COPPER_ORE, "4");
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
		mockSwapperPlugin(true);
		List<String> keys = new ArrayList<>();
		for (int i = 0; i < 100; i++)
		{
			int id = 1000 + i;
			itemNames.put(id, String.format("Item %03d", i));
			keys.add("menuentryswapper.item_" + id);
			config.put("item_" + id, "4");
		}
		when(configManager.getConfigurationKeys("menuentryswapper.item_")).thenReturn(keys);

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

	private Plugin mockSwapperPlugin(boolean active)
	{
		Plugin swapper = mock(Plugin.class);
		when(swapper.getName()).thenReturn("Menu Entry Swapper");
		when(pluginManager.getPlugins()).thenReturn(List.of(swapper));
		when(pluginManager.isPluginActive(swapper)).thenReturn(active);
		return swapper;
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
		onEdt(plugin::startUp);
		return plugin;
	}

	private void openPanel() throws Exception
	{
		onEdt(panel::onActivate);
		settle();
	}

	private void hover(int itemId, String option) throws Exception
	{
		Widget widget = mock(Widget.class);
		when(widget.getId()).thenReturn(InterfaceID.Inventory.ITEMS);
		when(widget.getItemId()).thenReturn(itemId);
		MenuEntry entry = mock(MenuEntry.class);
		when(entry.getOption()).thenReturn(option);
		when(entry.getType()).thenReturn(MenuAction.CC_OP);
		when(entry.getWidget()).thenReturn(widget);
		Menu menu = mock(Menu.class);
		when(menu.getMenuEntries()).thenReturn(new MenuEntry[]{mock(MenuEntry.class), entry});
		when(client.getMenu()).thenReturn(menu);
		injector.getInstance(LeftClickTracker.class).onPostMenuSort(new PostMenuSort());
		settle();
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
			Container rowsPanel = find(panel, JPanel.class, p -> p.getLayout() instanceof DynamicGridLayout);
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

	private void settle() throws Exception
	{
		for (int i = 0; i < 5; i++)
		{
			clientThread.runFrame();
			onEdt(() -> {});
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
