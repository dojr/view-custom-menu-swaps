package com.viewcustommenuswaps;

import java.util.Locale;
import lombok.Value;

/**
 * Describes a single modification to a right-click menu, whether discovered from
 * a plugin's saved configuration or observed live while hovering/opening menus.
 */
@Value
class MenuChange
{
	enum ChangeType
	{
		LEFT_CLICK_SWAP,
		SHIFT_CLICK_SWAP,
		HOTKEY_SWAP,
		HIDE,
		DEPRIORITIZE,
		RENAME
	}

	enum TargetKind
	{
		ITEM("Item"),
		WORN_ITEM("Worn"),
		OBJECT("Object"),
		NPC("NPC"),
		UI("UI"),
		GROUND_ITEM("Ground"),
		PLAYER("Player"),
		RULE("Rule");

		private final String label;

		TargetKind(String label)
		{
			this.label = label;
		}

		String getLabel()
		{
			return label;
		}
	}

	String plugin;
	ChangeType changeType;
	TargetKind targetKind;
	int itemId;
	String target;
	String originalOption;
	String option;
	String context;

	boolean isHideLike()
	{
		return changeType == ChangeType.HIDE || changeType == ChangeType.DEPRIORITIZE;
	}

	boolean isSwapLike()
	{
		return !isHideLike();
	}

	/**
	 * Normalized grouping key for the "By Change" view, merging case differences
	 * (e.g. "Drop" from Menu Entry Swapper and "drop" from Custom Menu Swaps).
	 */
	String getActionGroupKey()
	{
		String prefix;
		switch (changeType)
		{
			case HIDE:
				prefix = "hide:";
				break;
			case DEPRIORITIZE:
				prefix = "deprioritize:";
				break;
			case RENAME:
				prefix = "rename:";
				break;
			default:
				prefix = "swap:";
				break;
		}
		return prefix + option.trim().toLowerCase(Locale.ROOT);
	}

	/**
	 * Human-readable action heading for the "By Change" view.
	 */
	String getActionDisplayLabel()
	{
		String normalizedOption = formatOptionDisplay(option);
		switch (changeType)
		{
			case HIDE:
				return "Hide: " + normalizedOption;
			case DEPRIORITIZE:
				return "Deprioritize: " + normalizedOption;
			case RENAME:
				return "Rename -> " + normalizedOption;
			default:
				return "Swap -> " + normalizedOption;
		}
	}

	/**
	 * Concise description of the change for display in a row subtitle.
	 */
	String getChangeSummary()
	{
		StringBuilder sb = new StringBuilder();
		boolean contextUsedAsPrefix = false;
		if (targetKind == TargetKind.WORN_ITEM)
		{
			sb.append("Worn · ");
		}
		else if (targetKind == TargetKind.UI)
		{
			if (context != null && !context.isEmpty() && !"Observed".equals(context))
			{
				sb.append(context).append(" · ");
				contextUsedAsPrefix = true;
			}
			else
			{
				sb.append(targetKind.getLabel()).append(" · ");
			}
		}
		else if (targetKind == TargetKind.OBJECT || targetKind == TargetKind.NPC
			|| targetKind == TargetKind.GROUND_ITEM || targetKind == TargetKind.PLAYER)
		{
			sb.append(targetKind.getLabel()).append(" · ");
		}

		switch (changeType)
		{
			case LEFT_CLICK_SWAP:
				appendSwap(sb, originalOption, option);
				break;
			case SHIFT_CLICK_SWAP:
				sb.append("Shift: ");
				appendSwap(sb, originalOption, option);
				break;
			case HOTKEY_SWAP:
				sb.append(context != null && !context.isEmpty() ? context : "Hotkey").append(": ");
				contextUsedAsPrefix = true;
				appendSwap(sb, originalOption, option);
				break;
			case HIDE:
				sb.append("Hide ").append(option);
				break;
			case DEPRIORITIZE:
				sb.append("Deprioritize ").append(option);
				break;
			case RENAME:
				sb.append("Rename: ");
				appendSwap(sb, originalOption, option);
				break;
		}

		if (context != null && !context.isEmpty() && !contextUsedAsPrefix)
		{
			sb.append(" (").append(context).append(')');
		}

		return sb.toString();
	}

	private static void appendSwap(StringBuilder sb, String original, String swapped)
	{
		if (original != null && !original.isEmpty())
		{
			if (original.equalsIgnoreCase(swapped))
			{
				sb.append("Stays ").append(swapped);
			}
			else
			{
				sb.append(original).append(" -> ").append(swapped);
			}
		}
		else
		{
			sb.append("-> ").append(swapped);
		}
	}

	private static String formatOptionDisplay(String raw)
	{
		String trimmed = raw.trim();
		if (trimmed.isEmpty())
		{
			return trimmed;
		}
		// Preserve mixed-case strings like "Walk here" or "Ferox Enclave",
		// while capitalizing all-lowercase text rules like "drop" or "talk-to".
		if (trimmed.equals(trimmed.toLowerCase(Locale.ROOT)))
		{
			return Character.toUpperCase(trimmed.charAt(0)) + trimmed.substring(1);
		}
		return trimmed;
	}
}
