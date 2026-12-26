package com.viewcustommenuswaps;

import lombok.Value;

/** An inventory item whose left-click is not the game's own. */
@Value
class ChangedClick
{
	enum Source
	{
		MENU_ENTRY_SWAPPER,
		OTHER
	}

	Source source;
	int itemId;
	String name;
	String originalOption;
	String option;
}
