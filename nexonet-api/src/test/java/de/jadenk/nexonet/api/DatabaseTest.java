package de.jadenk.nexonet.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.jadenk.nexonet.api.spi.DefaultNexoNetApi;
import de.jadenk.nexonet.api.spi.Transport;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

class DatabaseTest {

    private static Transport answering(JsonElement answer) {
        return new Transport() {
            @Override
            public JsonElement call(String op, JsonObject args) {
                assertEquals("database", op);
                return answer;
            }

            @Override
            public void subscribe(Consumer<JsonArray> services) {
            }

            @Override
            public boolean bridged() {
                return true;
            }
        };
    }

    @Test
    void readsCredentials() {
        JsonElement answer = JsonParser.parseString("{\"type\":\"mariadb\",\"host\":\"127.0.0.1\",\"port\":3306,"
                + "\"database\":\"nexonet\",\"user\":\"nexonet\",\"password\":\"geheim\","
                + "\"url\":\"jdbc:mysql://127.0.0.1:3306/nexonet\"}");
        Database db = new DefaultNexoNetApi(answering(answer)).database().orElseThrow();
        assertTrue(db.mariadb());
        assertEquals("127.0.0.1:3306", db.address());
        assertEquals("jdbc:mysql://127.0.0.1:3306/nexonet", db.url());
        assertEquals("jdbc:mysql://127.0.0.1:3306/luckperms", db.url("luckperms"));
        assertFalse(db.toString().contains("geheim"), "the password never shows up in logs");
    }

    @Test
    void emptyWithoutDatabase() {
        assertTrue(new DefaultNexoNetApi(answering(JsonNull.INSTANCE)).database().isEmpty());
        assertTrue(new DefaultNexoNetApi(answering(null)).database().isEmpty());
    }
}
