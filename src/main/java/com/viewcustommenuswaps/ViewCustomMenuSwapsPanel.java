package com.viewcustommenuswaps;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GridLayout;
import java.awt.Point;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.inject.Inject;
import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.border.Border;
import javax.swing.border.EmptyBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import net.runelite.client.game.ItemManager;
import net.runelite.client.ui.ColorScheme;
import net.runelite.client.ui.DynamicGridLayout;
import net.runelite.client.ui.FontManager;
import net.runelite.client.ui.PluginPanel;
import net.runelite.client.util.ImageUtil;
import net.runelite.client.util.LinkBrowser;
import net.runelite.client.util.SwingUtil;

/**
 * Side panel showing inventory items whose left-click has been swapped by Menu Entry Swapper
 * or another plugin.
 */
class ViewCustomMenuSwapsPanel extends PluginPanel
{
	private static final String GITHUB_URL = "https://github.com/dojr/view-custom-menu-swaps";
	private static final Icon GITHUB_ICON;
	private static final Icon GITHUB_HOVER_ICON;
	private static final Border PANEL_BORDER = new EmptyBorder(10, 10, 10, 10);
	private static final Border EMPTY_BORDER = BorderFactory.createEmptyBorder();
	private static final Border HEADING_BORDER = new EmptyBorder(8, 0, 2, 0);
	private static Font cachedLabelFont;
	private static Dimension cachedLabelSize;

	static
	{
		BufferedImage githubIcon = ImageUtil.loadImageResource(ViewCustomMenuSwapsPanel.class, "github.png");
		GITHUB_ICON = new ImageIcon(ImageUtil.alphaOffset(githubIcon, 0.6f));
		GITHUB_HOVER_ICON = new ImageIcon(githubIcon);
	}

	private final class ClickEntry
	{
		final ChangedClick click;
		final String lowerName;
		private JPanel row;

		ClickEntry(ChangedClick click)
		{
			this.click = click;
			this.lowerName = click.getName().toLowerCase(Locale.ROOT);
		}

		JPanel getRow()
		{
			if (row == null)
			{
				row = buildRow(click);
			}
			return row;
		}
	}

	private final LeftClickTracker leftClickTracker;
	private final ItemManager itemManager;
	private final JTextField searchField = createSearchField("Search items", this::searchChanged);
	private final JPanel rows = new JPanel(new DynamicGridLayout(0, 1, 0, 2));
	private final JScrollPane scrollPane;

	// Null until loaded; sorted by ChangedClick.Source then name
	private List<ClickEntry> clickEntries;
	private boolean active;

	@Inject
	ViewCustomMenuSwapsPanel(LeftClickTracker leftClickTracker, ItemManager itemManager)
	{
		super(false);
		this.leftClickTracker = leftClickTracker;
		this.itemManager = itemManager;

		setLayout(new BorderLayout(0, 8));
		setBackground(ColorScheme.DARK_GRAY_COLOR);
		setBorder(PANEL_BORDER);

		rows.setBackground(ColorScheme.DARK_GRAY_COLOR);
		JPanel north = new JPanel(new BorderLayout());
		north.setBackground(ColorScheme.DARK_GRAY_COLOR);
		north.add(rows, BorderLayout.NORTH);
		scrollPane = new JScrollPane(north);
		scrollPane.setBorder(EMPTY_BORDER);
		scrollPane.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);

		JPanel header = new JPanel(new BorderLayout(0, 6));
		header.setOpaque(false);
		header.add(buildTitle(), BorderLayout.NORTH);
		header.add(searchField, BorderLayout.CENTER);
		header.add(createSmallLabel("<html>What changes the left-click of items.<br>"
			+ "Hover items to check for other plugins.</html>"), BorderLayout.SOUTH);

		add(header, BorderLayout.NORTH);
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
	}

	void reset()
	{
		clickEntries = null;
		if (!searchField.getText().isEmpty())
		{
			searchField.setText("");
		}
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
		if (active)
		{
			refresh();
		}
	}

	void refresh()
	{
		leftClickTracker.getChangedClicks(changedClicks ->
		{
			List<ClickEntry> entries = new ArrayList<>(changedClicks.size());
			for (ChangedClick click : changedClicks)
			{
				entries.add(new ClickEntry(click));
			}
			clickEntries = entries;
			showRows();
		});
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

	private void searchChanged()
	{
		scrollPane.getViewport().setViewPosition(new Point());
		showRows();
	}

	private void showRows()
	{
		if (clickEntries == null)
		{
			return;
		}

		rows.removeAll();
		String search = searchField.getText().trim().toLowerCase(Locale.ROOT);
		boolean searching = !search.isEmpty();

		ChangedClick.Source currentHeading = null;
		for (ClickEntry entry : clickEntries)
		{
			if (searching && !entry.lowerName.contains(search))
			{
				continue;
			}
			ChangedClick.Source source = entry.click.getSource();
			if (source != currentHeading)
			{
				rows.add(buildHeading(source));
				currentHeading = source;
			}
			rows.add(entry.getRow());
		}

		if (rows.getComponentCount() == 0)
		{
			rows.add(createSmallLabel(searching ? "Nothing found" : "No changes found"));
		}
		rows.revalidate();
		rows.repaint();
	}

	private static JLabel buildHeading(ChangedClick.Source source)
	{
		String text = source == ChangedClick.Source.MENU_ENTRY_SWAPPER
			? "Menu Entry Swapper"
			: "Other plugins";
		JLabel heading = new JLabel(text);
		heading.setForeground(Color.WHITE);
		heading.setFont(FontManager.getRunescapeBoldFont());
		heading.setBorder(HEADING_BORDER);
		if (source == ChangedClick.Source.MENU_ENTRY_SWAPPER)
		{
			heading.setToolTipText("These also apply to other versions of the item, such as other doses");
		}
		else
		{
			heading.setToolTipText("<html>Seen while hovering. RuneLite does not tell which plugin made the change.<br>"
				+ "Menu Entry Swapper's built-in swaps are listed here too.</html>");
		}
		return heading;
	}

	private JPanel buildRow(ChangedClick click)
	{
		boolean unchanged = click.getOption().equals(click.getOriginalOption());
		JLabel options = createNameLabel(unchanged
			? "Stays " + click.getOption()
			: click.getOriginalOption() + " -> " + click.getOption());
		options.setFont(FontManager.getRunescapeSmallFont());
		options.setForeground(ColorScheme.LIGHT_GRAY_COLOR);

		JPanel text = new JPanel(new GridLayout(2, 1));
		text.setOpaque(false);
		text.add(createNameLabel(click.getName()));
		text.add(options);

		JPanel row = new JPanel(new BorderLayout(6, 0));
		row.setBackground(ColorScheme.DARKER_GRAY_COLOR);
		row.setToolTipText(click.getName());
		row.add(new ItemIcon(itemManager, click.getItemId()), BorderLayout.WEST);
		row.add(text, BorderLayout.CENTER);
		return row;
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
