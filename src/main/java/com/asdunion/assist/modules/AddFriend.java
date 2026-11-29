package com.asdunion.assist.modules;

import com.asdunion.assist.AsdUnionsAssist;
import com.asdunion.assist.utils.FriendManager;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.settings.StringSetting;
import meteordevelopment.meteorclient.systems.modules.Module;

/**
 * FDP-style friend adder. Type a name into the text box (it is committed after
 * a short pause) or press C while looking at a player to toggle them. The
 * friends themselves live in Meteor's built-in Friends system, not here.
 */
public class AddFriend extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<String> addFriend = sgGeneral.add(new StringSetting.Builder()
        .name("add-friend")
        .description("Type a player name. It is added to Meteor's friends after a short pause.")
        .defaultValue("")
        .onChanged(FriendManager.INSTANCE::queueName)
        .build()
    );

    private final Setting<Boolean> showMessages = sgGeneral.add(new BoolSetting.Builder()
        .name("show-messages")
        .description("Show a chat message when a friend is added or removed.")
        .defaultValue(true)
        .build()
    );

    public AddFriend() {
        // No module keybind: the C key is handled by the global FriendManager
        // listener so it works without this module needing to be enabled.
        super(AsdUnionsAssist.CATEGORY, "add-friend",
            "Add friends by name or with C while looking at a player.");
    }

    public boolean showMessages() {
        return showMessages.get();
    }

    /** Clear the text box after a name has been committed. */
    public void clearName() {
        addFriend.set("");
    }
}
