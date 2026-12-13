package codes.castled.allium.minecraft;

import codes.castled.allium.brigadier.NativeUpdates;
import net.minecraft.core.Holder;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.server.dialog.ActionButton;
import net.minecraft.server.dialog.CommonButtonData;
import net.minecraft.server.dialog.CommonDialogData;
import net.minecraft.server.dialog.DialogAction;
import net.minecraft.server.dialog.MultiActionDialog;
import net.minecraft.server.dialog.NoticeDialog;
import net.minecraft.server.dialog.action.StaticAction;
import net.minecraft.server.dialog.body.DialogBody;
import net.minecraft.server.dialog.body.PlainMessage;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/** Vanilla changelog dialog for loaders on Minecraft 1.21.6 and newer. */
public final class MinecraftUpdateDialog {
    private static final int BODY_WIDTH = 320;
    private static final int BUTTON_WIDTH = 150;

    private MinecraftUpdateDialog() {}

    public static void show(ServerPlayer player, NativeUpdates.Changelog changelog) {
        List<DialogBody> body = new ArrayList<>(changelog.notes.size());
        for (String note : changelog.notes) body.add(new PlainMessage(MinecraftLanguageText.component(note), BODY_WIDTH));
        CommonDialogData base = new CommonDialogData(MinecraftLanguageText.component(changelog.title), Optional.of(Component.literal("Allium")),
                true, false, DialogAction.CLOSE, body, Collections.emptyList());
        List<ActionButton> actions = new ArrayList<>(changelog.buttons.size());
        for (NativeUpdates.Button button : changelog.buttons) {
            ClickEvent click = button.command == null ? new ClickEvent.OpenUrl(button.link) : new ClickEvent.RunCommand(button.command);
            CommonButtonData data = new CommonButtonData(MinecraftLanguageText.component(button.label),
                    Optional.ofNullable(button.hover).map(MinecraftLanguageText::component), BUTTON_WIDTH);
            actions.add(new ActionButton(data, Optional.of(new StaticAction(click))));
        }
        CommonButtonData close = new CommonButtonData(MinecraftLanguageText.component(changelog.close), Optional.empty(), BUTTON_WIDTH);
        ActionButton closeButton = new ActionButton(close, Optional.empty());
        if (actions.isEmpty()) {
            player.openDialog(Holder.direct(new NoticeDialog(base, closeButton)));
        } else {
            player.openDialog(Holder.direct(new MultiActionDialog(base, actions,
                    Optional.of(closeButton), actions.size() == 1 ? 1 : 2)));
        }
    }
}
