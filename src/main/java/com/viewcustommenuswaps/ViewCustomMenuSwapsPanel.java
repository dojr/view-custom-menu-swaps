package com.viewcustommenuswaps;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GridLayout;
import java.awt.Point;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.inject.Inject;
import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.Timer;
import javax.swing.border.Border;
import javax.swing.border.EmptyBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import net.runelite.client.game.ItemManager;
import net.runelite.client.ui.ColorScheme;
import net.runelite.client.ui.DynamicGridLayout;
import net.runelite.client.ui.FontManager;
import net.runelite.client.ui.PluginPanel;
import net.runelite.client.ui.components.materialtabs.MaterialTab;
import net.runelite.client.ui.components.materialtabs.MaterialTabGroup;
import net.runelite.client.util.ImageUtil;
import net.runelite.client.util.LinkBrowser;
import net.runelite.client.util.SwingUtil;

/**
 * Side panel listing every changed right-click menu with two views:
 * <ul>
 *     <li><b>By Plugin</b> - filterable by the plugin making the change</li>
 *     <li><b>By Change</b> - filterable by what the menu is swapped to or what is hidden</li>
 * </ul>
 */
class ViewCustomMenuSwapsPanel extends PluginPanel
{
	enum ViewTab
	{
		BY_PLUGIN,
		BY_CHANGE
	}

	static final int REFRESH_DELAY_MS = 150;

	static final String FILTER_ALL = "__ALL__";
	static final String FILTER_ALL_SWAPS = "__ALL_SWAPS__";
	static final String FILTER_ALL_HIDDEN = "__ALL_HIDDEN__";

	private static final String GITHUB_URL = "https://github.com/dojr/view-custom-menu-swaps";
	private static final Icon GITHUB_ICON;
	private static final Icon GITHUB_HOVER_ICON;
	private static final Color HIDE_COLOR = new Color(235, 130, 130);
	private static final Border PANEL_BORDER = new EmptyBorder(10, 10, 10, 10);
	private static final Border EMPTY_BORDER = BorderFactory.createEmptyBorder();
	private static final Border HEADING_BORDER = new EmptyBorder(8, 0, 2, 0);
	private static final Border ROW_PADDING = new EmptyBorder(4, 6, 4, 6);
	private static Font cachedLabelFont;
	private static Dimension cachedLabelSize;

	static
	{
		BufferedImage githubIcon = ImageUtil.loadImageResource(ViewCustomMenuSwapsPanel.class, "github.png");
		GITHUB_ICON = new ImageIcon(ImageUtil.alphaOffset(githubIcon, 0.6f));
		GITHUB_HOVER_ICON = new ImageIcon(githubIcon);
	}

	static final class FilterOption
	{
		final String key;
		final String label;

		FilterOption(String key, String label)
		{
			this.key = key;
			this.label = label;
		}

		@Override
		public String toString()
		{
			return label;
		}
	}

	private final class ChangeEntry
	{
		final MenuChange change;
		final String searchText;
		final String actionGroupKey;
		final String actionDisplayLabel;
		private JPanel pluginRow;
		private JPanel changeRow;

		ChangeEntry(MenuChange change)
		{
			this.change = change;
			this.actionGroupKey = change.getActionGroupKey();
			this.actionDisplayLabel = change.getActionDisplayLabel();
			StringBuilder sb = new StringBuilder();
			sb.append(change.getTarget()).append(' ')
				.append(change.getOption()).append(' ')
				.append(change.getPlugin()).append(' ')
				.append(change.getTargetKind().getLabel());
			if (change.getOriginalOption() != null)
			{
				sb.append(' ').append(change.getOriginalOption());
			}
			if (change.getContext() != null)
			{
				sb.append(' ').append(change.getContext());
			}
			if (change.isHideLike())
			{
				sb.append(" hide hidden");
			}
			this.searchText = sb.toString().toLowerCase(Locale.ROOT);
		}

		JPanel getRow(boolean includePluginInSubtitle)
		{
			if (includePluginInSubtitle)
			{
				if (changeRow == null)
				{
					changeRow = buildRow(change, true);
				}
				return changeRow;
			}
			if (pluginRow == null)
			{
				pluginRow = buildRow(change, false);
			}
			return pluginRow;
		}
	}

	private final MenuChangeTracker menuChangeTracker;
	private final ItemManager itemManager;
	private final JTextField searchField = createSearchField("Search menus, actions, plugins", this::filterChanged);
	private final JComboBox<FilterOption> pluginFilterBox = new JComboBox<>();
	private final JComboBox<FilterOption> changeFilterBox = new JComboBox<>();
	private final JPanel filterHolder = new JPanel(new BorderLayout());
	private final JPanel rows = new JPanel(new DynamicGridLayout(0, 1, 0, 2));
	private final JScrollPane scrollPane;
	private final MaterialTabGroup tabGroup = new MaterialTabGroup();
	private final MaterialTab byPluginTab;
	private final MaterialTab byChangeTab;

	// Changes can be observed many times a second while the mouse moves, so refresh once for all of them
	final Timer refreshTimer = new Timer(REFRESH_DELAY_MS, e -> refresh());

	private List<MenuChange> loadedChanges;
	private List<ChangeEntry> entries;
	private ViewTab currentTab = ViewTab.BY_PLUGIN;
	private String selectedPluginKey = FILTER_ALL;
	private String selectedChangeKey = FILTER_ALL;
	private boolean updatingCombos;
	private boolean active;

	@Inject
	ViewCustomMenuSwapsPanel(MenuChangeTracker menuChangeTracker, ItemManager itemManager)
	{
		super(false);
		this.menuChangeTracker = menuChangeTracker;
		this.itemManager = itemManager;
		refreshTimer.setRepeats(false);

		setLayout(new BorderLayout(0, 8));
		setBackground(ColorScheme.DARK_GRAY_COLOR);
		setBorder(PANEL_BORDER);

		configureCombo(pluginFilterBox, () ->
		{
			FilterOption selected = (FilterOption) pluginFilterBox.getSelectedItem();
			selectedPluginKey = selected != null ? selected.key : FILTER_ALL;
			filterChanged();
		});
		configureCombo(changeFilterBox, () ->
		{
			FilterOption selected = (FilterOption) changeFilterBox.getSelectedItem();
			selectedChangeKey = selected != null ? selected.key : FILTER_ALL;
			filterChanged();
		});

		rows.setBackground(ColorScheme.DARK_GRAY_COLOR);
		JPanel north = new JPanel(new BorderLayout());
		north.setBackground(ColorScheme.DARK_GRAY_COLOR);
		north.add(rows, BorderLayout.NORTH);
		scrollPane = new JScrollPane(north);
		scrollPane.setBorder(EMPTY_BORDER);
		scrollPane.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);

		byPluginTab = new MaterialTab("By Plugin", tabGroup, null);
		byPluginTab.setOnSelectEvent(() ->
		{
			switchTab(ViewTab.BY_PLUGIN);
			return true;
		});
		byChangeTab = new MaterialTab("By Change", tabGroup, null);
		byChangeTab.setOnSelectEvent(() ->
		{
			switchTab(ViewTab.BY_CHANGE);
			return true;
		});
		tabGroup.addTab(byPluginTab);
		tabGroup.addTab(byChangeTab);
		tabGroup.select(byPluginTab);

		filterHolder.setOpaque(false);
		filterHolder.add(pluginFilterBox, BorderLayout.CENTER);

		JPanel controls = new JPanel(new DynamicGridLayout(0, 1, 0, 6));
		controls.setOpaque(false);
		controls.add(buildTitle());
		controls.add(tabGroup);
		controls.add(filterHolder);
		controls.add(searchField);
		controls.add(createSmallLabel("<html>Right-click menus changed by your plugins.<br>"
			+ "Hover or right-click in-game to catch others.</html>"));

		add(controls, BorderLayout.NORTH);
		add(scrollPane, BorderLayout.CENTER);
	}

	@Override
	public void onActivate()
	{
		active = true;
		refresh();
	}

	@Override
	public void onDeactivate()
	{
		active = false;
		refreshTimer.stop();
	}

	void reset()
	{
		loadedChanges = null;
		entries = null;
		selectedPluginKey = FILTER_ALL;
		selectedChangeKey = FILTER_ALL;
		if (!searchField.getText().isEmpty())
		{
			searchField.setText("");
		}
		rebuildFilterOptions();
		rows.removeAll();
		rows.revalidate();
		rows.repaint();
		if (active)
		{
			refresh();
		}
	}

	void refreshIfActive()
	{
		if (active && !refreshTimer.isRunning())
		{
			refreshTimer.start();
		}
	}

	void refresh()
	{
		menuChangeTracker.getMenuChanges(changes ->
		{
			if (changes.equals(loadedChanges))
			{
				return;
			}
			// Keep the rows of changes that are still there
			Map<MenuChange, ChangeEntry> previous = new HashMap<>();
			if (entries != null)
			{
				entries.forEach(entry -> previous.put(entry.change, entry));
			}
			List<ChangeEntry> loaded = new ArrayList<>(changes.size());
			for (MenuChange change : changes)
			{
				ChangeEntry entry = previous.remove(change);
				loaded.add(entry != null ? entry : new ChangeEntry(change));
			}
			loadedChanges = changes;
			entries = loaded;
			rebuildFilterOptions();
			showRows();
		});
	}

	void selectTab(ViewTab tab)
	{
		if (tab == ViewTab.BY_PLUGIN)
		{
			tabGroup.select(byPluginTab);
		}
		else
		{
			tabGroup.select(byChangeTab);
		}
	}

	void selectPluginFilter(String key)
	{
		selectedPluginKey = key != null ? key : FILTER_ALL;
		selectComboByKey(pluginFilterBox, selectedPluginKey);
		filterChanged();
	}

	void selectChangeFilter(String key)
	{
		selectedChangeKey = key != null ? key : FILTER_ALL;
		selectComboByKey(changeFilterBox, selectedChangeKey);
		filterChanged();
	}

	private void switchTab(ViewTab tab)
	{
		currentTab = tab;
		filterHolder.removeAll();
		filterHolder.add(tab == ViewTab.BY_PLUGIN ? pluginFilterBox : changeFilterBox, BorderLayout.CENTER);
		filterHolder.revalidate();
		filterHolder.repaint();
		scrollPane.getViewport().setViewPosition(new Point());
		showRows();
	}

	private JPanel buildTitle()
	{
		JLabel title = new JLabel("Custom Menu Swaps");
		title.setForeground(Color.WHITE);

		JButton githubButton = new JButton(GITHUB_ICON);
		githubButton.setRolloverIcon(GITHUB_HOVER_ICON);
		SwingUtil.removeButtonDecorations(githubButton);
		githubButton.setBorder(EMPTY_BORDER);
		githubButton.setToolTipText("Open View Custom Menu Swaps on GitHub");
		githubButton.addActionListener(e -> LinkBrowser.browse(GITHUB_URL));

		JPanel titleRow = new JPanel(new BorderLayout(6, 0));
		titleRow.setOpaque(false);
		titleRow.add(title, BorderLayout.CENTER);
		titleRow.add(githubButton, BorderLayout.EAST);
		return titleRow;
	}

	private void filterChanged()
	{
		scrollPane.getViewport().setViewPosition(new Point());
		showRows();
	}

	private void rebuildFilterOptions()
	{
		updatingCombos = true;
		try
		{
			List<ChangeEntry> list = entries != null ? entries : List.of();

			// Plugin filter options
			Map<String, Integer> pluginCounts = new LinkedHashMap<>();
			int swapCount = 0;
			int hideCount = 0;
			Map<String, Integer> actionCounts = new LinkedHashMap<>();
			Map<String, String> actionLabels = new LinkedHashMap<>();
			Map<String, Boolean> actionIsHide = new LinkedHashMap<>();

			for (ChangeEntry entry : list)
			{
				pluginCounts.merge(entry.change.getPlugin(), 1, Integer::sum);
				if (entry.change.isHideLike())
				{
					hideCount++;
				}
				else
				{
					swapCount++;
				}
				actionCounts.merge(entry.actionGroupKey, 1, Integer::sum);
				actionLabels.putIfAbsent(entry.actionGroupKey, entry.actionDisplayLabel);
				actionIsHide.putIfAbsent(entry.actionGroupKey, entry.change.isHideLike());
			}

			pluginFilterBox.removeAllItems();
			pluginFilterBox.addItem(new FilterOption(FILTER_ALL, "All plugins (" + list.size() + ")"));
			for (Map.Entry<String, Integer> e : pluginCounts.entrySet())
			{
				pluginFilterBox.addItem(new FilterOption(e.getKey(), e.getKey() + " (" + e.getValue() + ")"));
			}
			if (!selectComboByKey(pluginFilterBox, selectedPluginKey))
			{
				selectedPluginKey = FILTER_ALL;
				pluginFilterBox.setSelectedIndex(0);
			}

			// Change filter options
			changeFilterBox.removeAllItems();
			changeFilterBox.addItem(new FilterOption(FILTER_ALL, "All changes (" + list.size() + ")"));
			if (swapCount > 0)
			{
				changeFilterBox.addItem(new FilterOption(FILTER_ALL_SWAPS, "All swaps (" + swapCount + ")"));
			}
			if (hideCount > 0)
			{
				changeFilterBox.addItem(new FilterOption(FILTER_ALL_HIDDEN, "All hidden (" + hideCount + ")"));
			}

			List<String> sortedActions = new ArrayList<>(actionCounts.keySet());
			sortedActions.sort(Comparator
				.comparing((String k) -> Boolean.TRUE.equals(actionIsHide.get(k)))
				.thenComparing(k -> actionLabels.getOrDefault(k, k), String.CASE_INSENSITIVE_ORDER));
			for (String key : sortedActions)
			{
				changeFilterBox.addItem(new FilterOption(key, actionLabels.get(key) + " (" + actionCounts.get(key) + ")"));
			}
			if (!selectComboByKey(changeFilterBox, selectedChangeKey))
			{
				selectedChangeKey = FILTER_ALL;
				changeFilterBox.setSelectedIndex(0);
			}
		}
		finally
		{
			updatingCombos = false;
		}
	}

	private void showRows()
	{
		if (entries == null)
		{
			return;
		}

		rows.removeAll();
		String search = searchField.getText().trim().toLowerCase(Locale.ROOT);
		boolean searching = !search.isEmpty();

		if (currentTab == ViewTab.BY_PLUGIN)
		{
			showByPluginRows(search, searching);
		}
		else
		{
			showByChangeRows(search, searching);
		}

		if (rows.getComponentCount() == 0)
		{
			boolean filtered = searching
				|| (currentTab == ViewTab.BY_PLUGIN && !FILTER_ALL.equals(selectedPluginKey))
				|| (currentTab == ViewTab.BY_CHANGE && !FILTER_ALL.equals(selectedChangeKey));
			rows.add(createSmallLabel(filtered ? "Nothing found" : "No changes found"));
		}
		rows.revalidate();
		rows.repaint();
	}

	private void showByPluginRows(String search, boolean searching)
	{
		String currentHeading = null;
		boolean filterPlugin = !FILTER_ALL.equals(selectedPluginKey);

		for (ChangeEntry entry : entries)
		{
			if (filterPlugin && !selectedPluginKey.equals(entry.change.getPlugin()))
			{
				continue;
			}
			if (searching && !entry.searchText.contains(search))
			{
				continue;
			}
			String plugin = entry.change.getPlugin();
			if (!plugin.equals(currentHeading))
			{
				rows.add(buildPluginHeading(plugin));
				currentHeading = plugin;
			}
			rows.add(entry.getRow(false));
		}
	}

	private void showByChangeRows(String search, boolean searching)
	{
		List<ChangeEntry> matched = new ArrayList<>();
		for (ChangeEntry entry : entries)
		{
			if (!matchesChangeFilter(entry))
			{
				continue;
			}
			if (searching && !entry.searchText.contains(search))
			{
				continue;
			}
			matched.add(entry);
		}

		matched.sort(Comparator
			.comparing((ChangeEntry e) -> e.change.isHideLike())
			.thenComparing(e -> e.actionDisplayLabel, String.CASE_INSENSITIVE_ORDER)
			.thenComparing(e -> e.change.getTarget(), String.CASE_INSENSITIVE_ORDER)
			.thenComparing(e -> e.change.getPlugin(), String.CASE_INSENSITIVE_ORDER));

		String currentHeadingKey = null;
		for (ChangeEntry entry : matched)
		{
			if (!entry.actionGroupKey.equals(currentHeadingKey))
			{
				rows.add(buildActionHeading(entry.actionDisplayLabel, entry.change.isHideLike()));
				currentHeadingKey = entry.actionGroupKey;
			}
			rows.add(entry.getRow(true));
		}
	}

	private boolean matchesChangeFilter(ChangeEntry entry)
	{
		if (FILTER_ALL.equals(selectedChangeKey))
		{
			return true;
		}
		if (FILTER_ALL_SWAPS.equals(selectedChangeKey))
		{
			return entry.change.isSwapLike();
		}
		if (FILTER_ALL_HIDDEN.equals(selectedChangeKey))
		{
			return entry.change.isHideLike();
		}
		return selectedChangeKey.equals(entry.actionGroupKey);
	}

	private static JLabel buildPluginHeading(String pluginName)
	{
		JLabel heading = new JLabel(pluginName);
		heading.setForeground(Color.WHITE);
		heading.setFont(FontManager.getRunescapeBoldFont());
		heading.setBorder(HEADING_BORDER);
		if (ConfigMenuChangeCollector.PLUGIN_MES.equals(pluginName))
		{
			heading.setToolTipText("Custom swaps and enabled built-in swaps from RuneLite's Menu Entry Swapper");
		}
		else if (ConfigMenuChangeCollector.PLUGIN_OTHER.equals(pluginName))
		{
			heading.setToolTipText("<html>Observed while hovering or right-clicking in-game.<br>"
				+ "RuneLite does not report which plugin made the change.</html>");
		}
		return heading;
	}

	private static JLabel buildActionHeading(String label, boolean isHide)
	{
		JLabel heading = new JLabel(label);
		heading.setForeground(isHide ? HIDE_COLOR : Color.WHITE);
		heading.setFont(FontManager.getRunescapeBoldFont());
		heading.setBorder(HEADING_BORDER);
		return heading;
	}

	private JPanel buildRow(MenuChange change, boolean includePluginInSubtitle)
	{
		String subtitleText = includePluginInSubtitle
			? change.getChangeSummary() + " · " + change.getPlugin()
			: change.getChangeSummary();

		JLabel subtitle = createNameLabel(subtitleText);
		subtitle.setFont(FontManager.getRunescapeSmallFont());
		subtitle.setForeground(change.isHideLike() ? HIDE_COLOR : ColorScheme.LIGHT_GRAY_COLOR);

		JPanel text = new JPanel(new GridLayout(2, 1));
		text.setOpaque(false);
		text.add(createNameLabel(change.getTarget()));
		text.add(subtitle);

		JPanel row = new JPanel(new BorderLayout(6, 0));
		row.setBackground(ColorScheme.DARKER_GRAY_COLOR);
		row.setToolTipText(buildTooltip(change));
		if (change.getItemId() >= 0)
		{
			row.add(new ItemIcon(itemManager, change.getItemId()), BorderLayout.WEST);
		}
		else
		{
			row.setBorder(ROW_PADDING);
		}
		row.add(text, BorderLayout.CENTER);
		return row;
	}

	private static String buildTooltip(MenuChange change)
	{
		StringBuilder sb = new StringBuilder("<html>");
		sb.append("<b>").append(escapeHtml(change.getTarget())).append("</b><br>");
		sb.append("Plugin: ").append(escapeHtml(change.getPlugin())).append("<br>");
		sb.append("Type: ").append(escapeHtml(change.getTargetKind().getLabel())).append("<br>");
		sb.append("Change: ").append(escapeHtml(change.getChangeSummary()));
		sb.append("</html>");
		return sb.toString();
	}

	private static String escapeHtml(String raw)
	{
		if (raw == null)
		{
			return "";
		}
		return raw.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
	}

	private void configureCombo(JComboBox<FilterOption> combo, Runnable onSelect)
	{
		combo.setBackground(ColorScheme.DARKER_GRAY_COLOR);
		combo.setForeground(Color.WHITE);
		combo.setFocusable(false);
		combo.setPreferredSize(new Dimension(0, 26));
		combo.addActionListener(e ->
		{
			if (!updatingCombos)
			{
				onSelect.run();
			}
		});
	}

	private static boolean selectComboByKey(JComboBox<FilterOption> combo, String key)
	{
		for (int i = 0; i < combo.getItemCount(); i++)
		{
			FilterOption opt = combo.getItemAt(i);
			if (opt != null && opt.key.equals(key))
			{
				combo.setSelectedIndex(i);
				return true;
			}
		}
		return false;
	}

	private static JTextField createSearchField(String placeholder, Runnable onChange)
	{
		JTextField field = new JTextField();
		field.setBackground(ColorScheme.DARKER_GRAY_COLOR);
		field.setForeground(Color.WHITE);
		field.setCaretColor(Color.WHITE);
		field.putClientProperty("JTextField.placeholderText", placeholder);
		field.putClientProperty("JTextField.showClearButton", true);
		field.getDocument().addDocumentListener(new DocumentListener()
		{
			@Override
			public void insertUpdate(DocumentEvent e)
			{
				onChange.run();
			}

			@Override
			public void removeUpdate(DocumentEvent e)
			{
				onChange.run();
			}

			@Override
			public void changedUpdate(DocumentEvent e)
			{
			}
		});
		return field;
	}

	private static JLabel createNameLabel(String name)
	{
		JLabel label = new JLabel();
		label.putClientProperty("html.disable", Boolean.TRUE);
		label.setText(name);
		label.setForeground(Color.WHITE);
		Font font = label.getFont();
		if (font != null)
		{
			if (font != cachedLabelFont || cachedLabelSize == null)
			{
				cachedLabelFont = font;
				cachedLabelSize = new Dimension(0, label.getFontMetrics(font).getHeight());
			}
			label.setPreferredSize(cachedLabelSize);
		}
		else
		{
			label.setPreferredSize(new Dimension(0, label.getPreferredSize().height));
		}
		return label;
	}

	private static JLabel createSmallLabel(String text)
	{
		JLabel label = new JLabel(text);
		label.setFont(FontManager.getRunescapeSmallFont());
		label.setForeground(ColorScheme.LIGHT_GRAY_COLOR);
		return label;
	}
}
