package org.cloudburstmc.proxypass.auth;

import com.google.gson.*;
import lombok.experimental.UtilityClass;
import lombok.extern.log4j.Log4j2;
import net.lenni0451.commons.httpclient.HttpClient;
import net.lenni0451.commons.httpclient.retry.RetryConfig;
import net.raphimc.minecraftauth.MinecraftAuth;
import net.raphimc.minecraftauth.bedrock.BedrockAuthManager;
import net.raphimc.minecraftauth.msa.model.MsaDeviceCode;
import net.raphimc.minecraftauth.msa.service.impl.DeviceCodeMsaAuthService;
import org.cloudburstmc.proxypass.Configuration;

import javax.annotation.Nullable;
import java.awt.*;
import java.io.IOException;
import java.io.Reader;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

/**
 * Signs in to Xbox Live and keeps the signed-in accounts in auth.json.
 */
@Log4j2
@UtilityClass
public class AuthHandler {

    private final Path AUTH_PATH = Paths.get(".").resolve("auth.json");
    private final HttpClient CLIENT = MinecraftAuth.createHttpClient()
            .setConnectTimeout(15_000)
            .setRetryConfig(new RetryConfig(3, 50));
    private final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    /**
     * The account the CLI proxies as, or null in offline mode.
     *
     * @param gameVersion The game version the account signs in for, as Xbox Live is told
     */
    @Nullable
    public Account authenticateCli(Configuration configuration, String gameVersion) throws IOException, InterruptedException, TimeoutException {
        Configuration.AccountSettings settings = configuration.getAccount();
        if (!settings.isOnlineMode()) {
            return null;
        }

        List<JsonObject> saved = readAccounts();
        Account account;
        if (saved.isEmpty()) {
            account = login(gameVersion, AuthHandler::showDeviceCode);
        } else {
            account = fromJson(select(saved, settings.getDefaultName()), gameVersion);
            account.refreshIfExpired();
        }

        if (settings.isRemember()) {
            saveAccount(account);
        }

        return account;
    }

    /**
     * Signs in with a device code, which the consumer shows to the user.
     */
    public Account login(String gameVersion, Consumer<MsaDeviceCode> deviceCode) throws IOException, InterruptedException, TimeoutException {
        BedrockAuthManager manager = BedrockAuthManager.create(CLIENT, gameVersion).login(DeviceCodeMsaAuthService::new, deviceCode);
        Account account = new Account(manager);
        account.refreshIfExpired();
        return account;
    }

    public Account fromJson(JsonObject json, String gameVersion) {
        return new Account(BedrockAuthManager.fromJson(CLIENT, gameVersion, json));
    }

    /**
     * The saved accounts, oldest first. A missing or unreadable file has none.
     */
    public synchronized List<JsonObject> readAccounts() {
        if (Files.notExists(AUTH_PATH)) {
            return List.of();
        }

        try (Reader reader = Files.newBufferedReader(AUTH_PATH)) {
            JsonArray array = GSON.fromJson(reader, JsonArray.class);
            List<JsonObject> accounts = new ArrayList<>();
            if (array != null) {
                for (JsonElement element : array) {
                    if (element.isJsonObject()) {
                        accounts.add(element.getAsJsonObject());
                    }
                }
            }

            return accounts;
        } catch (IOException | JsonParseException e) {
            log.warn("Unable to read {}, ignoring saved accounts", AUTH_PATH, e);
            return List.of();
        }
    }

    /**
     * Saves the account, replacing any saved one with the same XUID.
     */
    public synchronized void saveAccount(Account account) {
        JsonObject json = account.toJson();
        String xuid = AccountIdentity.of(json).xuid();

        JsonArray array = new JsonArray();
        for (JsonObject saved : readAccounts()) {
            if (xuid == null || !Objects.equals(AccountIdentity.of(saved).xuid(), xuid)) {
                array.add(saved);
            }
        }
        array.add(json);

        try {
            Files.writeString(AUTH_PATH, GSON.toJson(array));
        } catch (IOException e) {
            log.warn("Unable to save the account to {}", AUTH_PATH, e);
        }
    }

    private JsonObject select(List<JsonObject> accounts, String name) {
        if (!name.isBlank()) {
            for (JsonObject account : accounts) {
                if (AccountIdentity.of(account).matches(name.trim())) {
                    return account;
                }
            }

            log.warn("No saved account matches account.default \"{}\", using {}", name, AccountIdentity.of(accounts.getFirst()));
        }

        return accounts.getFirst();
    }

    private void showDeviceCode(MsaDeviceCode code) {
        URI uri = URI.create(code.getDirectVerificationUri());
        log.info("Sign in at {} with the code {}", uri, code.getUserCode());

        if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
            try {
                Desktop.getDesktop().browse(uri);
            } catch (IOException e) {
                log.warn("Unable to open a browser", e);
            }
        }
    }
}
