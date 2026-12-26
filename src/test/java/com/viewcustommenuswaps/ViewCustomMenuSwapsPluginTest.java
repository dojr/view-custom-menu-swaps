package com.viewcustommenuswaps;

import net.runelite.client.RuneLite;
import net.runelite.client.externalplugins.ExternalPluginManager;

public class ViewCustomMenuSwapsPluginTest
{
	public static void main(String[] args) throws Exception
	{
		ExternalPluginManager.loadBuiltin(ViewCustomMenuSwapsPlugin.class);
		RuneLite.main(args);
	}
}
