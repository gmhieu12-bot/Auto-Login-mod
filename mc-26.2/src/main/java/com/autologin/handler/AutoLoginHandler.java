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
    private static int pendingTicks = -1;
    private static Screen targetScreen = null;

    private static boolean sessionLoggedIn = false;
    private static boolean dialogHandled = false;
    private static boolean chatLoginPending = false;
    private static int chatLoginTicks = -1;
    private static String chatCommandToSend = null;

    public static void init() {
        // Đặt lại trạng thái khi vào server hoặc ngắt kết nối
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> resetSession());
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> resetSession());

        // 1. Nhận diện và xử lý Dialog UI
        ScreenEvents.AFTER_INIT.register((client, screen, scaledWidth, scaledHeight) -> {
            if (!AutoLoginConfig.isEnabled()) return;

            if (isLoginDialog(screen)) {
                targetScreen = screen;
                pendingTicks = AutoLoginConfig.getDelayTicks();
                // Nếu xuất hiện Dialog thì hủy lệnh chat pending để ưu tiên Dialog
                chatLoginPending = false;
            }
        });

        // 2. Lắng nghe tin nhắn chat / system từ server (tự động nhập qua chat nếu không có Dialog)
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            handleIncomingMessage(message.getString());
        });

        ClientReceiveMessageEvents.CHAT.register((message, signedMessage, sender, params, receptionTimestamp) -> {
            handleIncomingMessage(message.getString());
        });

        // 3. Client tick event
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            // Xử lý Dialog UI
            if (pendingTicks > 0) {
                pendingTicks--;
                if (pendingTicks == 0 && targetScreen != null) {
                    Screen active = com.autologin.util.ScreenHelper.getScreen(client);
                    if (AutoLoginConfig.isEnabled() && active == targetScreen) {
                        executeSubmission(client, targetScreen);
                    }
                    targetScreen = null;
                }
            }

            // Xử lý Chat Auto-Login (nếu không có Dialog)
            if (chatLoginPending && chatLoginTicks > 0) {
                chatLoginTicks--;
                if (chatLoginTicks == 0) {
                    chatLoginPending = false;
                    Screen active = com.autologin.util.ScreenHelper.getScreen(client);
                    if (isLoginDialog(active)) {
                        return;
                    }
                    executeChatSubmission(client);
                }
            }
        });
    }

    public static void resetSession() {
        sessionLoggedIn = false;
        dialogHandled = false;
        chatLoginPending = false;
        chatLoginTicks = -1;
        chatCommandToSend = null;
        targetScreen = null;
        pendingTicks = -1;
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
        if (!AutoLoginConfig.isEnabled() || !AutoLoginConfig.isChatAutoLoginEnabled()) return;

        if (sessionLoggedIn || dialogHandled) return;

        if (isLoginSuccessMessage(rawText)) {
            sessionLoggedIn = true;
            chatLoginPending = false;
            return;
        }

        if (isChatLoginPrompt(rawText)) {
            Minecraft client = Minecraft.getInstance();
            if (client == null) return;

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

            chatLoginPending = true;
            chatLoginTicks = Math.max(5, AutoLoginConfig.getDelayTicks());
        }
    }

    private static void executeChatSubmission(Minecraft client) {
        if (client == null || client.player == null || client.player.connection == null) return;
        if (chatCommandToSend == null || chatCommandToSend.isEmpty()) return;

        try {
            client.player.connection.sendCommand(chatCommandToSend);
            sessionLoggedIn = true;
            String cmdName = chatCommandToSend.startsWith("register") ? "/register" : "/login";
            sendSystemNotification(client, "§a[AutoLogin] Không phát hiện Dialog, đã tự động nhập lệnh " + cmdName + " qua chat!");
        } catch (Throwable t) {
            t.printStackTrace();
        }
    }

    public static boolean isLoginTitle(String rawTitle) {
        if (rawTitle == null) return false;
        String title = rawTitle.toLowerCase();
        return title.contains("welcome back")
                || title.contains("login")
                || title.contains("đăng nhập")
                || title.contains("dang nhap")
                || title.contains("xác thực")
                || title.contains("mật khẩu");
    }

    public static boolean isLoginDialog(Screen screen) {
        if (screen == null) return false;

        if (isLoginTitle(screen.getTitle().getString())) {
            return true;
        }

        if (screen instanceof DialogScreen<?>) {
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

        if (!editBoxes.isEmpty()) {
            EditBox passwordBox = editBoxes.getFirst();
            passwordBox.setValue(password);
            if (Minecraft.getInstance() != null) {
                try {
                    passwordBox.setFocused(true);
                } catch (Throwable ignored) {
                }
            }
        }

        Button actionButton = selectActionButton(buttons);
        if (actionButton != null && actionButton.active) {
            return triggerButtonPress(actionButton);
        }
        return false;
    }

    private static void executeSubmission(Minecraft client, Screen screen) {
        ServerData server = client.getCurrentServer();
        String serverIp = server != null ? server.ip : null;

        String password = AutoLoginConfig.getPassword(serverIp);
        if (password == null || password.isEmpty()) {
            sendSystemNotification(client, "§c[AutoLogin] Chưa cài mật khẩu! Mở Mod Menu hoặc gõ lệnh: §e/autologin");
            return;
        }

        boolean clicked = submitToContainer(screen, password);
        if (clicked) {
            dialogHandled = true;
            sessionLoggedIn = true;
            chatLoginPending = false;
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
}
