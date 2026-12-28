package com.autologin;

import com.autologin.config.AutoLoginConfig;
import com.autologin.handler.AutoLoginHandler;
import net.minecraft.SharedConstants;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.events.AbstractContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

public class AutoLoginSelfTest {

    @BeforeAll
    public static void setupMinecraftBootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    public void testConfigPersistenceAndFallback(@TempDir Path tempDir) {
        File testConfig = tempDir.resolve("autologin_test.json").toFile();
        AutoLoginConfig.setCustomConfigFileForTest(testConfig);

        AutoLoginConfig.setDefaultPassword("GlobalPass123");
        AutoLoginConfig.setPassword("Play.ServerVN.Net:25565", "SecretPass999");

        // Reload from disk to verify JSON serialization
        AutoLoginConfig.load();

        assertEquals("SecretPass999", AutoLoginConfig.getPassword("play.servervn.net:25565"),
            "Must retrieve exact server password regardless of uppercase/lowercase IP");
        assertEquals("GlobalPass123", AutoLoginConfig.getPassword("other.server.com"),
            "Must fall back to defaultPassword when server IP is not in the map");
    }

    @Test
    public void testVietnameseTitleAndButtonRecognition() {
        assertTrue(AutoLoginHandler.isLoginTitle("✦ | ĐĂNG NHẬP SƯ PHỤ"),
            "Must recognize Vietnamese dialog title '✦ | ĐĂNG NHẬP SƯ PHỤ'");
        assertTrue(AutoLoginHandler.isLoginTitle("Welcome Back!"),
            "Must recognize English dialog title 'Welcome Back!'");

        AtomicBoolean cancelClicked = new AtomicBoolean(false);
        AtomicBoolean loginClicked = new AtomicBoolean(false);

        Button cancelBtn = Button.builder(Component.literal("Hủy bỏ"), b -> cancelClicked.set(true)).bounds(0, 0, 80, 20).build();
        Button loginBtn = Button.builder(Component.literal("[ ĐĂNG NHẬP ]"), b -> loginClicked.set(true)).bounds(0, 0, 120, 20).build();

        List<Button> buttons = List.of(cancelBtn, loginBtn);
        Button selected = AutoLoginHandler.selectActionButton(buttons);

        assertSame(loginBtn, selected, "Must select '[ ĐĂNG NHẬP ]' button over cancel button");

        boolean triggered = AutoLoginHandler.triggerButtonPress(selected);
        assertTrue(triggered, "triggerButtonPress must return true");
        assertTrue(loginClicked.get(), "Button.OnPress callback for '[ ĐĂNG NHẬP ]' must be executed!");
        assertFalse(cancelClicked.get(), "Cancel button must NOT be clicked");
    }

    @Test
    public void testEndToEndNestedContainerSubmission() {
        AtomicBoolean submitted = new AtomicBoolean(false);

        // Build a nested ContainerEventHandler hierarchy mimicking DialogScreen -> ScrollableLayout$Container -> EditBox + Button
        EditBox passwordBox = new EditBox(null, 0, 0, 200, 20, Component.literal("🔑 Mật Khẩu"));
        Button signInBtn = Button.builder(Component.literal("[ ĐĂNG NHẬP ]"), b -> submitted.set(true)).bounds(0, 30, 200, 20).build();

        AbstractContainerEventHandler innerScrollContainer = new AbstractContainerEventHandler() {
            private final List<GuiEventListener> children = List.of(passwordBox);
            @Override
            public List<? extends GuiEventListener> children() {
                return children;
            }
        };

        AbstractContainerEventHandler mockDialogScreen = new AbstractContainerEventHandler() {
            private final List<GuiEventListener> children = new ArrayList<>(List.of(innerScrollContainer, signInBtn));
            @Override
            public List<? extends GuiEventListener> children() {
                return children;
            }
        };

        boolean result = AutoLoginHandler.submitToContainer(mockDialogScreen, "HaruPass2026");

        assertTrue(result, "submitToContainer must succeed");
        assertEquals("HaruPass2026", passwordBox.getValue(), "EditBox must be populated with the exact password");
        assertTrue(submitted.get(), "The '[ ĐĂNG NHẬP ]' button callback must be fired after filling the password");
    }

    @Test
    public void testChatLoginPromptRecognition() {
        // Vietnamese prompts
        assertTrue(AutoLoginHandler.isChatLoginPrompt("✦ | Vui lòng đăng nhập bằng lệnh: /login <mật khẩu>"),
            "Must recognize Vietnamese /login chat prompt");
        assertTrue(AutoLoginHandler.isChatLoginPrompt("Dùng lệnh /login <pass> để vào server"),
            "Must recognize /login command prompt");
        assertTrue(AutoLoginHandler.isChatLoginPrompt("Vui lòng nhập mật khẩu để xác thực tài khoản"),
            "Must recognize Vietnamese natural password prompt");
        assertTrue(AutoLoginHandler.isChatLoginPrompt("Dùng /register <pass> <pass> để tạo tài khoản"),
            "Must recognize /register prompt");

        // English prompts
        assertTrue(AutoLoginHandler.isChatLoginPrompt("Please log in with /login <password>"),
            "Must recognize English login prompt");
        assertTrue(AutoLoginHandler.isChatLoginPrompt("Use /register <password> <password> to register"),
            "Must recognize English register prompt");

        // Non-prompts / Success messages
        assertFalse(AutoLoginHandler.isChatLoginPrompt("Đăng nhập thành công! Chúc bạn chơi game vui vẻ."),
            "Success message must not be treated as a prompt");
        assertFalse(AutoLoginHandler.isChatLoginPrompt("Login successful! Welcome to the server."),
            "English success message must not be treated as a prompt");
        assertFalse(AutoLoginHandler.isChatLoginPrompt("Người chơi Steve đã tham gia trò chơi"),
            "Normal join message must not be treated as a prompt");
        assertFalse(AutoLoginHandler.isChatLoginPrompt("Chào mừng bạn quay trở lại!"),
            "Welcome message without prompt must not trigger auto-login");

        // Success message detector
        assertTrue(AutoLoginHandler.isLoginSuccessMessage("Đăng nhập thành công!"),
            "Must recognize Vietnamese login success message");
        assertTrue(AutoLoginHandler.isLoginSuccessMessage("Login successful!"),
            "Must recognize English login success message");
    }

    @Test
    public void testChatAutoLoginConfig(@TempDir Path tempDir) {
        File testConfig = tempDir.resolve("chat_autologin_test.json").toFile();
        AutoLoginConfig.setCustomConfigFileForTest(testConfig);

        assertTrue(AutoLoginConfig.isChatAutoLoginEnabled(), "Chat auto-login must be enabled by default");

        AutoLoginConfig.setChatAutoLoginEnabled(false);
        assertFalse(AutoLoginConfig.isChatAutoLoginEnabled(), "Chat auto-login must be disabled after toggle");

        AutoLoginConfig.load();
        assertFalse(AutoLoginConfig.isChatAutoLoginEnabled(), "Chat auto-login state must persist across reloads");

        AutoLoginConfig.setChatAutoLoginEnabled(true);
        assertTrue(AutoLoginConfig.isChatAutoLoginEnabled(), "Chat auto-login can be re-enabled");
    }

    @Test
    public void testIgnoredScreenRecognition() {
        assertTrue(AutoLoginHandler.isIgnoredScreen("net.minecraft.client.gui.screens.inventory.InventoryScreen", "InventoryScreen"),
            "InventoryScreen (pressing 'E') must be strictly ignored and never treated as a dialog");
        assertTrue(AutoLoginHandler.isIgnoredScreen("net.minecraft.client.gui.screens.inventory.ContainerScreen", "ContainerScreen"),
            "ContainerScreen must be strictly ignored");
        assertTrue(AutoLoginHandler.isIgnoredScreen("net.minecraft.client.gui.screens.ChatScreen", "ChatScreen"),
            "ChatScreen must be strictly ignored");
        assertTrue(AutoLoginHandler.isIgnoredScreen("net.minecraft.client.gui.screens.PauseScreen", "PauseScreen"),
            "PauseScreen must be strictly ignored");
        assertTrue(AutoLoginHandler.isIgnoredScreen("net.minecraft.client.gui.screens.ManageServerScreen", "ManageServerScreen"),
            "Add/Edit Server screen must be strictly ignored");
        assertTrue(AutoLoginHandler.isIgnoredScreen("net.minecraft.client.gui.screens.EditServerScreen", "EditServerScreen"),
            "EditServerScreen must be strictly ignored");
        assertTrue(AutoLoginHandler.isIgnoredScreen("net.minecraft.client.gui.screens.DirectJoinServerScreen", "DirectJoinServerScreen"),
            "DirectJoinServerScreen must be strictly ignored");
        assertTrue(AutoLoginHandler.isIgnoredScreen("ru.vidtu.ias.screen.AccountScreen", "AccountScreen"),
            "In-Game Account Switcher screen must be strictly ignored");
        assertTrue(AutoLoginHandler.isIgnoredScreen("ru.vidtu.ias.screen.OfflinePopupScreen", "OfflinePopupScreen"),
            "IAS popup screen must be strictly ignored");
        assertTrue(AutoLoginHandler.isIgnoredScreen("com.viaversion.viafabricplus.screen.impl.ProtocolSelectionScreen", "ProtocolSelectionScreen"),
            "ViaFabricPlus screen must be strictly ignored");
        assertFalse(AutoLoginHandler.isIgnoredScreen("com.custom.CustomLoginScreen", "CustomLoginScreen"),
            "Custom login dialog screen must not be ignored");
    }

    @Test
    public void testSubmitToContainerRequiresEditBox() {
        AtomicBoolean clicked = new AtomicBoolean(false);
        Button okBtn = Button.builder(Component.literal("OK"), b -> clicked.set(true)).bounds(0, 0, 100, 20).build();
        AbstractContainerEventHandler buttonOnlyScreen = new AbstractContainerEventHandler() {
            private final List<GuiEventListener> children = List.of(okBtn);
            @Override
            public List<? extends GuiEventListener> children() {
                return children;
            }
        };

        assertFalse(AutoLoginHandler.submitToContainer(buttonOnlyScreen, "Secret123"),
            "Must NOT click buttons on screens that contain no EditBox password input");
        assertFalse(clicked.get(), "Button callback must NOT fire when there is no EditBox");
    }

    @Test
    public void testSessionSingleExecutionAndSingleplayerGuard() {
        AutoLoginHandler.resetSession();

        assertFalse(AutoLoginHandler.isSingleplayerMode(), "Initial singleplayer mode must be false");
        assertFalse(AutoLoginHandler.isChatLoginAttempted(), "Initial chat login attempted must be false");

        // Simulate singleplayer mode
        AutoLoginHandler.setSingleplayerModeForTest(true);
        assertTrue(AutoLoginHandler.isSingleplayerMode(), "Singleplayer mode must be active");

        // Singleplayer message should be ignored completely
        AutoLoginHandler.handleIncomingMessage("Please /login 123456");
        assertFalse(AutoLoginHandler.isChatLoginAttempted(), "Singleplayer mode must never trigger chat login");

        // Simulate multiplayer mode and mark chat login as attempted
        AutoLoginHandler.setSingleplayerModeForTest(false);
        AutoLoginHandler.setChatLoginAttemptedForTest(true);

        // Once attempted, further messages must not re-trigger
        AutoLoginHandler.handleIncomingMessage("Please /login 123456");
        assertTrue(AutoLoginHandler.isChatLoginAttempted(), "Must remain attempted");

        // Reset session on new server join
        AutoLoginHandler.resetSession();
        assertFalse(AutoLoginHandler.isChatLoginAttempted(), "Reset session must clear attempted flag for next server join");
    }
}
