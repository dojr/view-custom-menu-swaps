package com.viewcustommenuswaps;

import java.awt.image.BufferedImage;
import javax.inject.Inject;
import javax.swing.SwingUtilities;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.GameState;
import net.runelite.api.events.GameStateChanged;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.ConfigChanged;
import net.runelite.client.events.PluginChanged;
import net.runelite.client.events.ProfileChanged;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.ui.ClientToolbar;
import net.runelite.client.ui.NavigationButton;
import net.runelite.client.util.ImageUtil;

@Slf4j
@PluginDescriptor(
	name = "View Custom Menu Swaps",
	description = "View right-click menu swaps and hides across all plugins, filterable by plugin or by change",
	tags = {"menu", "swap", "swapper", "hide", "left-click", "shift-click", "right-click"}
)
public class ViewCustomMenuSwapsPlugin extends Plugin
{
	@Inject
	private ClientToolbar clientToolbar;

	@Inject
	private EventBus eventBus;

	@Inject
	private MenuChangeTracker menuChangeTracker;

	private ViewCustomMenuSwapsPanel panel;
	private NavigationButton navButton;

	@Override
	protected void startUp()
	{
		menuChangeTracker.register(eventBus);

		panel = injector.getInstance(ViewCustomMenuSwapsPanel.class);
		menuChangeTracker.setChangeListener(() -> SwingUtilities.invokeLater(panel::refreshIfActive));

		final BufferedImage icon = ImageUtil.loadImageResource(ViewCustomMenuSwapsPlugin.class, "icon.png");
		navButton = NavigationButton.builder()
			.tooltip("View Custom Menu Swaps")
			.icon(icon)
			.priority(5)
			.panel(panel)
			.build();

		clientToolbar.addNavigation(navButton);
		log.debug("View Custom Menu Swaps started");
	}

	@Override
	protected void shutDown()
	{
		if (navButton != null)
		{
			clientToolbar.removeNavigation(navButton);
			navButton = null;
		}
		menuChangeTracker.setChangeListener(() -> {});
		panel = null;
		menuChangeTracker.clear();
		menuChangeTracker.unregister(eventBus);
		log.debug("View Custom Menu Swaps stopped");
	}

	@Subscribe
	public void onProfileChanged(ProfileChanged event)
	{
		menuChangeTracker.clear();
		SwingUtilities.invokeLater(panel::reset);
	}

	@Subscribe
	public void onConfigChanged(ConfigChanged event)
	{
		if (ConfigMenuChangeCollector.isTrackedConfigGroup(event.getGroup()))
		{
			menuChangeTracker.invalidateConfig();
			SwingUtilities.invokeLater(panel::refreshIfActive);
		}
	}

	@Subscribe
	public void onPluginChanged(PluginChanged event)
	{
		menuChangeTracker.clear();
		SwingUtilities.invokeLater(panel::refreshIfActive);
	}

	@Subscribe
	public void onGameStateChanged(GameStateChanged event)
	{
		// Members items lose their options on free worlds
		if (event.getGameState() == GameState.LOGGED_IN)
		{
			menuChangeTracker.clearItemDefinitions();
			SwingUtilities.invokeLater(panel::refreshIfActive);
		}
	}
}
