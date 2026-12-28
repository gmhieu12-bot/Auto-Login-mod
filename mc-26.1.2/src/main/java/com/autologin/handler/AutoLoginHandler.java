package com.autologin.handler;

import com.autologin.config.AutoLoginConfig;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.ImageButton;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.dialog.DialogScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.network.chat.Component;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

public class AutoLoginHandler {
    private static boolean singleplayerMode = false;
    private static boolean sessionLoggedIn = false;
    private static boolean dialogDetected = false;
    private static boolean dialogHandled = false;
    private static boolean chatLoginAttempted = false;
    private static boolean chatLoginPending = false;
    private static int chatLoginTicks = -1;
    private static int dialogWaitingTicks = -1;
    private static String chatCommandToSend = null;

    private static int pendingTicks = -1;
    private static Screen targetScreen = null;

    public static void init() {
        // Đặt lại trạng thái khi vào server hoặc ngắt kết nối
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> onServerJoin(client));
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> resetSession());

        // 1. Nhận diện và xử lý Dialog UI (chỉ hoạt động khi đã vào Multiplayer Server và chưa đăng nhập)
        ScreenEvents.AFTER_INIT.register((client, screen, scaledWidth, scaledHeight) -> {
            if (singleplayerMode || sessionLoggedIn || dialogHandled || !AutoLoginConfig.isEnabled()) return;
            if (!isMultiplayer(client)) return;

            if (isIgnoredScreen(screen)) return;

            if (isLoginDialog(screen)) {
                dialogDetected = true;
                dialogWaitingTicks = -1; // Đã thấy Dialog, hủy fallback sang chat
                chatLoginPending = false;
                targetScreen = screen;
                pendingTicks = Math.max(1, AutoLoginConfig.getDelayTicks());
            }
        });

        // 2. Lắng nghe tin nhắn chat / system từ server (tự động nhập qua chat nếu server yêu cầu)
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            handleIncomingMessage(message.getString());
        });

        ClientReceiveMessageEvents.CHAT.register((message, signedMessage, sender, params, receptionTimestamp) -> {
            handleIncomingMessage(message.getString());
        });

        // 3. Client tick event
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (singleplayerMode) return;
            if (!isMultiplayer(client)) return;

            // Xử lý Dialog UI
            if (pendingTicks > 0) {
                pendingTicks--;
                if (pendingTicks == 0 && targetScreen != null) {
                    Screen active = com.autologin.util.ScreenHelper.getScreen(client);
                    if (AutoLoginConfig.isEnabled() && active == targetScreen && !isIgnoredScreen(targetScreen)) {
                        executeSubmission(client, targetScreen);
                    }
                    targetScreen = null;
                }
            }

            // Chờ xem có Dialog xuất hiện không sau khi vào server
            // Nếu quá thời gian chờ (mặc định ~30-40 ticks) mà không có Dialog, tự động chuyển sang Chat Auto-Login đúng 1 lần
            if (!dialogDetected && dialogWaitingTicks > 0) {
                dialogWaitingTicks--;
                if (dialogWaitingTicks == 0) {
                    dialogWaitingTicks = -1;
                    if (AutoLoginConfig.isEnabled() && AutoLoginConfig.isChatAutoLoginEnabled() && !chatLoginAttempted && !sessionLoggedIn) {
                        triggerChatAutoLoginFallback(client);
                    }
                }
            }

            // Xử lý Chat Auto-Login (nếu không có Dialog)
            if (chatLoginPending && chatLoginTicks > 0) {
                chatLoginTicks--;
                if (chatLoginTicks == 0) {
                    chatLoginPending = false;
                    if (chatLoginAttempted || sessionLoggedIn || dialogHandled) return;

                    Screen active = com.autologin.util.ScreenHelper.getScreen(client);
                    if (isLoginDialog(active)) {
                        return;
                    }
                    executeChatSubmission(client);
                }
            }
        });
    }

    public static boolean isMultiplayer(Minecraft client) {
        if (client == null) return false;
        try {
            if (client.hasSingleplayerServer() || client.isLocalServer() || client.isSingleplayer()) return false;
            return client.getCurrentServer() != null;
        } catch (Throwable t) {
            return false;
        }
    }

    public static void onServerJoin(Minecraft client) {
        resetSession();
        if (!isMultiplayer(client)) {
            singleplayerMode = true;
            return;
        }
        singleplayerMode = false;

        if (!AutoLoginConfig.isEnabled()) return;

        // Bắt đầu đếm ngược chờ Dialog xuất hiện
        if (AutoLoginConfig.isChatAutoLoginEnabled()) {
            dialogWaitingTicks = Math.max(30, AutoLoginConfig.getDelayTicks() + 15);
        }
    }

    public static void resetSession() {
        singleplayerMode = false;
        sessionLoggedIn = false;
        dialogDetected = false;
        dialogHandled = false;
        chatLoginAttempted = false;
        chatLoginPending = false;
        chatLoginTicks = -1;
        dialogWaitingTicks = -1;
        chatCommandToSend = null;
        targetScreen = null;
        pendingTicks = -1;
    }

    public static void triggerChatAutoLoginFallback(Minecraft client) {
        if (client == null || singleplayerMode || !isMultiplayer(client)) return;
        if (sessionLoggedIn || dialogHandled || chatLoginAttempted || chatLoginPending) return;

        ServerData server = client.getCurrentServer();
        String serverIp = server != null ? server.ip : null;
        String password = AutoLoginConfig.getPassword(serverIp);
        if (password == null || password.isEmpty()) return;

        if (chatCommandToSend == null) {
            chatCommandToSend = "login " + password;
        }

        chatLoginPending = true;
        chatLoginTicks = Math.max(5, AutoLoginConfig.getDelayTicks());
    }

    public static boolean isLoginSuccessMessage(String rawText) {
        if (rawText == null || rawText.isEmpty()) return false;
        String text = rawText.toLowerCase();
        return (text.contains("đăng nhập") || text.contains("dang nhap") || text.contains("login") || text.contains("xác thực"))
                && (text.contains("thành công") || text.contains("thanh cong") || text.contains("successful") || text.contains("correct"));
    }

    public static boolean isChatLoginPrompt(String rawText) {
        if (rawText == null || rawText.isEmpty()) return false;
        String text = rawText.toLowerCase();

        if (isLoginSuccessMessage(rawText)) return false;

        return text.contains("/login")
                || text.contains("/l ")
                || text.contains("/dangnhap")
                || text.contains("/xacthuc")
                || text.contains("/register")
                || text.contains("/reg ")
                || text.contains("đăng nhập")
                || text.contains("dang nhap")
                || text.contains("mật khẩu")
                || text.contains("mat khau")
                || text.contains("xác thực")
                || text.contains("xac thuc")
                || text.contains("đăng ký")
                || text.contains("dang ky")
                || text.contains("please login")
                || text.contains("please log in")
                || text.contains("type /login")
                || text.contains("use /login")
                || text.contains("login with");
    }

    public static void handleIncomingMessage(String rawText) {
        if (rawText == null || rawText.isEmpty()) return;
        if (singleplayerMode) return;
        Minecraft client = Minecraft.getInstance();
        if (!isMultiplayer(client)) return;

        if (!AutoLoginConfig.isEnabled() || !AutoLoginConfig.isChatAutoLoginEnabled()) return;

        // Đã đăng nhập hoặc đã gửi lệnh chat rồi thì TUYỆT ĐỐI KHÔNG làm lại
        if (sessionLoggedIn || dialogHandled || chatLoginAttempted || chatLoginPending) return;

        if (isLoginSuccessMessage(rawText)) {
            sessionLoggedIn = true;
            chatLoginAttempted = true;
            chatLoginPending = false;
            dialogWaitingTicks = -1;
            return;
        }

        if (isChatLoginPrompt(rawText)) {
            Screen active = com.autologin.util.ScreenHelper.getScreen(client);
            if (isLoginDialog(active)) return;

            ServerData server = client.getCurrentServer();
            String serverIp = server != null ? server.ip : null;
            String password = AutoLoginConfig.getPassword(serverIp);
            if (password == null || password.isEmpty()) return;

            String textLower = rawText.toLowerCase();
            if ((textLower.contains("/register") || textLower.contains("đăng ký") || textLower.contains("dang ky"))
                    && !textLower.contains("/login") && !textLower.contains("đăng nhập") && !textLower.contains("dang nhap")) {
                chatCommandToSend = "register " + password + " " + password;
            } else {
                chatCommandToSend = "login " + password;
            }

            // Nhận diện được prompt thì hủy đếm ngược dialog, chuyển thẳng sang chat login
            dialogWaitingTicks = -1;
            chatLoginPending = true;
            chatLoginTicks = Math.max(5, AutoLoginConfig.getDelayTicks());
        }
    }

    private static void executeChatSubmission(Minecraft client) {
        if (client == null || client.player == null || client.player.connection == null) {
            chatLoginPending = true;
            chatLoginTicks = 5;
            return;
        }

        if (singleplayerMode || !isMultiplayer(client) || chatLoginAttempted || sessionLoggedIn || dialogHandled) return;

        ServerData server = client.getCurrentServer();
        String serverIp = server != null ? server.ip : null;
        String password = AutoLoginConfig.getPassword(serverIp);
        if (password == null || password.isEmpty()) {
            chatLoginAttempted = true;
            sendSystemNotification(client, "§c[AutoLogin] Chưa cài mật khẩu! Mở Mod Menu hoặc gõ lệnh: §e/autologin");
            return;
        }

        if (chatCommandToSend == null || chatCommandToSend.isEmpty()) {
            chatCommandToSend = "login " + password;
        }

        // ĐÁNH DẤU CHỈ GỬI ĐÚNG 1 LẦN DUY NHẤT TRONG SUỐT PHIÊN KẾT NỐI SERVER
        chatLoginAttempted = true;
        sessionLoggedIn = true;

        try {
            client.player.connection.sendCommand(chatCommandToSend);
            String cmdName = chatCommandToSend.startsWith("register") ? "/register" : "/login";
            sendSystemNotification(client, "§a[AutoLogin] Không phát hiện Dialog, đã tự động chuyển sang nhập " + cmdName + " qua chat!");
        } catch (Throwable t) {
            t.printStackTrace();
        }
    }

    public static boolean isIgnoredScreen(String className, String simpleName) {
        if (className == null || simpleName == null) return true;
        String lowerClass = className.toLowerCase();

        return simpleName.contains("Inventory")
                || simpleName.contains("Container")
                || simpleName.contains("Chest")
                || simpleName.contains("Furnace")
                || simpleName.contains("Crafting")
                || simpleName.contains("Anvil")
                || simpleName.contains("Enchant")
                || simpleName.contains("Hopper")
                || simpleName.contains("Dispenser")
                || simpleName.contains("Dropper")
                || simpleName.contains("Brewing")
                || simpleName.contains("Beacon")
                || simpleName.contains("Merchant")
                || simpleName.contains("Villager")
                || simpleName.contains("Chat")
                || simpleName.contains("Pause")
                || simpleName.contains("Options")
                || simpleName.contains("Death")
                || simpleName.contains("Disconnect")
                || simpleName.contains("ReceivingLevel")
                || simpleName.contains("Progress")
                || simpleName.contains("Title")
                || simpleName.contains("Multiplayer")
                || simpleName.contains("EditServer")
                || simpleName.contains("AddServer")
                || simpleName.contains("ManageServer")
                || simpleName.contains("DirectConnect")
                || simpleName.contains("DirectJoin")
                || simpleName.contains("SelectWorld")
                || simpleName.contains("CreateWorld")
                || simpleName.contains("EditWorld")
                || simpleName.contains("Account")
                || simpleName.contains("PackSelection")
                || simpleName.contains("ConfirmScreen")
                || simpleName.contains("SignEdit")
                || simpleName.contains("BookEdit")
                || simpleName.contains("CommandBlock")
                || simpleName.contains("StructureBlock")
                || simpleName.contains("JigsawBlock")
                || simpleName.contains("SocialInteractions")
                || simpleName.contains("Advancements")
                || simpleName.contains("Stats")
                || simpleName.contains("Report")
                || simpleName.contains("EditBox")
                || simpleName.contains("Config")
                || lowerClass.contains("cloth")
                || lowerClass.contains("modmenu")
                || lowerClass.contains("autologin")
                || lowerClass.contains(".ias.")
                || lowerClass.contains("viafabric");
    }

    public static boolean isIgnoredScreen(Screen screen) {
        if (screen == null) return true;
        return isIgnoredScreen(screen.getClass().getName(), screen.getClass().getSimpleName());
    }

    public static boolean isLoginTitle(String rawTitle) {
        if (rawTitle == null || rawTitle.isEmpty()) return false;
        String title = rawTitle.toLowerCase();
        return title.contains("welcome back")
                || title.contains("login")
                || title.contains("đăng nhập")
                || title.contains("dang nhap")
                || title.contains("xác thực")
                || title.contains("mật khẩu");
    }

    public static boolean isLoginDialog(Screen screen) {
        if (screen == null || isIgnoredScreen(screen)) return false;

        if (isLoginTitle(screen.getTitle().getString()) || screen instanceof DialogScreen<?>) {
            List<EditBox> editBoxes = new ArrayList<>();
            List<Button> buttons = new ArrayList<>();
            scanWidgetsRecursively(screen, editBoxes, buttons);
            return !editBoxes.isEmpty() && !buttons.isEmpty();
        }
        return false;
    }

    public static void scanWidgetsRecursively(ContainerEventHandler parent, List<EditBox> editBoxes, List<Button> buttons) {
        if (parent == null || parent.children() == null) return;
        for (GuiEventListener child : parent.children()) {
            if (child instanceof EditBox eb) {
                editBoxes.add(eb);
            } else if (child instanceof Button btn && !(child instanceof ImageButton)) {
                buttons.add(btn);
            }
            if (child instanceof ContainerEventHandler nested) {
                scanWidgetsRecursively(nested, editBoxes, buttons);
            }
        }
    }

    public static Button selectActionButton(List<Button> buttons) {
        if (buttons == null || buttons.isEmpty()) return null;

        for (Button btn : buttons) {
            String label = btn.getMessage().getString().toLowerCase();
            if (label.contains("đăng nhập") || label.contains("dang nhap")
                    || label.contains("sign in") || label.contains("login")
                    || label.contains("xác nhận") || label.contains("xac nhan")
                    || label.contains("tiếp tục") || label.contains("submit")
                    || label.contains("vào") || label.contains("ok")) {
                return btn;
            }
        }

        for (Button btn : buttons) {
            String label = btn.getMessage().getString().toLowerCase();
            if (!label.contains("cancel") && !label.contains("hủy")
                    && !label.contains("thoát") && !label.contains("disconnect")
                    && !label.contains("quên") && !label.contains("forgot")) {
                return btn;
            }
        }

        return buttons.getFirst();
    }

    public static boolean submitToContainer(ContainerEventHandler root, String password) {
        if (root == null || password == null || password.isEmpty()) return false;

        List<EditBox> editBoxes = new ArrayList<>();
        List<Button> buttons = new ArrayList<>();
        scanWidgetsRecursively(root, editBoxes, buttons);

        if (editBoxes.isEmpty()) {
            return false;
        }

        EditBox passwordBox = editBoxes.getFirst();
        passwordBox.setValue(password);
        if (Minecraft.getInstance() != null) {
            try {
                passwordBox.setFocused(true);
            } catch (Throwable ignored) {
            }
        }

        Button actionButton = selectActionButton(buttons);
        if (actionButton != null && actionButton.active) {
            return triggerButtonPress(actionButton);
        }
        return false;
    }

    private static void executeSubmission(Minecraft client, Screen screen) {
        if (client == null || singleplayerMode || !isMultiplayer(client) || sessionLoggedIn || dialogHandled) return;
        if (isIgnoredScreen(screen)) return;

        ServerData server = client.getCurrentServer();
        String serverIp = server != null ? server.ip : null;

        String password = AutoLoginConfig.getPassword(serverIp);
        if (password == null || password.isEmpty()) {
            dialogHandled = true;
            chatLoginAttempted = true;
            chatLoginPending = false;
            dialogWaitingTicks = -1;
            sendSystemNotification(client, "§c[AutoLogin] Chưa cài mật khẩu! Mở Mod Menu hoặc gõ lệnh: §e/autologin");
            return;
        }

        boolean clicked = submitToContainer(screen, password);
        if (clicked) {
            dialogHandled = true;
            sessionLoggedIn = true;
            chatLoginAttempted = true; // Đã xử lý Dialog, tuyệt đối không chat login nữa
            chatLoginPending = false;
            dialogWaitingTicks = -1;
            sendSystemNotification(client, "§a[AutoLogin] Đã tự động điền mật khẩu và ấn nút đăng nhập!");
        }
    }

    private static void sendSystemNotification(Minecraft client, String message) {
        if (client != null && client.player != null) {
            client.player.sendSystemMessage(Component.literal(message));
        }
    }

    public static boolean triggerButtonPress(Button button) {
        if (button == null) return false;

        try {
            for (Field field : Button.class.getDeclaredFields()) {
                if (Button.OnPress.class.isAssignableFrom(field.getType())) {
                    field.setAccessible(true);
                    Button.OnPress onPressCallback = (Button.OnPress) field.get(button);
                    if (onPressCallback != null) {
                        onPressCallback.onPress(button);
                        return true;
                    }
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }

        Class<?> curr = button.getClass();
        while (curr != null && curr != Object.class) {
            for (Method m : curr.getDeclaredMethods()) {
                if (m.getName().equals("onPress")) {
                    try {
                        m.setAccessible(true);
                        if (m.getParameterCount() == 0) {
                            m.invoke(button);
                            return true;
                        } else if (m.getParameterCount() == 1) {
                            m.invoke(button, new Object[]{null});
                            return true;
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
            curr = curr.getSuperclass();
        }

        return false;
    }

    // Getters for testing
    public static boolean isSingleplayerMode() { return singleplayerMode; }
    public static void setSingleplayerModeForTest(boolean val) { singleplayerMode = val; }
    public static boolean isSessionLoggedIn() { return sessionLoggedIn; }
    public static boolean isChatLoginAttempted() { return chatLoginAttempted; }
    public static void setChatLoginAttemptedForTest(boolean val) { chatLoginAttempted = val; }
    public static boolean isDialogHandled() { return dialogHandled; }
}
