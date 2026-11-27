package org.imdtv.iptvtv.data.remote

import java.io.IOException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class RemoteConfigApiTest {
    @Test fun postsCredentialsOnlyInJsonToConfiguredHttpsEndpoint() = runTest {
        var captured: Request? = null
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            captured = chain.request()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"schema_version":1,"status":"not_configured"}""".toResponseBody("application/json".toMediaType())).build()
        }.build()
        assertEquals("not_configured", RemoteConfigApi(client, "https://example.test").fetch(DeviceIdentity("AA:BB:CC:DD:EE:FF", "001234")).status)
        assertEquals("POST", captured!!.method)
        assertEquals("https://example.test/functions/v1/get-device-playlist", captured!!.url.toString())
        val buffer = okio.Buffer(); captured!!.body!!.writeTo(buffer)
        val input = Json.parseToJsonElement(buffer.readUtf8()).jsonObject
        assertEquals("001234", input.getValue("device_key").jsonPrimitive.content)
        assertEquals("1", input.getValue("schema_version").jsonPrimitive.content)
        assertEquals(setOf("schema_version", "device_id", "device_key"), input.keys)
    }

    @Test fun unauthorizedAndOfflineStayTypedAndDoNotExposeResponseSecrets() = runTest {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(401).message("Unauthorized")
                .body("secret-password".toResponseBody()).build()
        }.build()
        try { RemoteConfigApi(client, "https://example.test").fetch(DeviceIdentity("AA:BB:CC:DD:EE:FF", "001234")); fail() }
        catch (e: RemoteHttpException) { assertEquals(401, e.status); assertFalse(e.message!!.contains("secret-password")) }
        val offline = OkHttpClient.Builder().addInterceptor { throw IOException("offline") }.build()
        try { RemoteConfigApi(offline, "https://example.test").fetch(DeviceIdentity("AA:BB:CC:DD:EE:FF", "001234")); fail() }
        catch (_: IOException) { }
    }

    @Test fun rejectsHttpAndUnknownSchema() = runTest {
        try { RemoteConfigApi(OkHttpClient(), "http://example.test"); fail() } catch (_: IllegalArgumentException) { }
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"schema_version":2,"status":"unchanged"}""".toResponseBody()).build()
        }.build()
        try { RemoteConfigApi(client, "https://example.test").fetch(DeviceIdentity("AA:BB:CC:DD:EE:FF", "001234")); fail() }
        catch (_: RemoteResponseException) { }
    }

    @Test fun httpErrorsKeepOnlyKnownCodesAndNeverEchoServerSecrets() = runTest {
        for ((body, expected) in listOf(
            """{"error":{"code":"invalid_request","message":"secret-password"}}""" to "invalid_request",
            """{"error":{"code":"secret-password"}}""" to null,
            "<html>secret-password</html>" to null,
            "x".repeat(10000) to null,
        )) {
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(400).message("Bad Request")
                    .body(body.toResponseBody()).build()
            }.build()
            try { RemoteConfigApi(client, "https://example.test").fetch(DeviceIdentity("AA:BB:CC:DD:EE:FF", "001234")); fail() }
            catch (e: RemoteHttpException) {
                assertEquals(400, e.status)
                assertEquals(expected, e.errorCode)
                assertFalse(e.toString().contains("secret-password"))
            }
        }
    }

    @Test fun remotePlaylistUrlsKeepExplicitSchemesAndDefaultBareAddressesToHttp() = runTest {
        for (type in listOf("m3u", "xtream")) for (url in listOf(
            "http://provider.test:8080/path/?token=a%2Fb+z&empty=",
            "https://provider.test:8443/path/?token=a%2Fb+z&empty=",
            "provider.test:8080/path/?token=a%2Fb+z&empty=",
        )) {
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body("""{"schema_version":1,"status":"configured","playlist":{
                        "id":"6bc172a4-4f54-43a1-9ef3-7fcd734f578c","revision":1,"updated_at":"2026-11-27T12:00:00Z",
                        "type":"$type","name":"Test","url":"$url",
                        "username":${if (type == "xtream") "\"user\"" else "null"},
                        "password":${if (type == "xtream") "\"pass\"" else "null"}}}""".toResponseBody()).build()
            }.build()
            val playlist = RemoteConfigApi(client, "https://example.test").fetch(DeviceIdentity("AA:BB:CC:DD:EE:FF", "001234")).playlist!!
            assertEquals(if ("://" in url) url else "http://$url", playlist.url)
            assertEquals(playlist.url, playlist.provider(null).url)
        }
    }
    private suspend fun fetchJson(body: String): RemoteResponse {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody()).build()
        }.build()
        return RemoteConfigApi(client, "https://example.test").fetch(DeviceIdentity("AA:BB:CC:DD:EE:FF", "001234"))
    }

    @Test fun acceptsNullDefaultsEmptyCredentialsAndUsesHostForMissingName() = runTest {
        val p = fetchJson("""{"schema_version":1,"status":"configured","playlist":{
            "id":"arbitrary-id","revision":0,"updated_at":"opaque-timestamp","type":"m3u",
            "url":"  http://user:p%40ss@192.0.2.1:8080/list?password=a%26b+z&token=%23  ",
            "username":"","password":"","user_agent":"","stream_format":null,"epg_urls":null}}""").playlist!!
        assertEquals("http://user:p%40ss@192.0.2.1:8080/list?password=a%26b+z&token=%23", p.url)
        assertEquals("192.0.2.1", p.name)
        assertNull(p.username); assertNull(p.password); assertNull(p.userAgent)
        assertEquals("ts", p.streamFormat); assertTrue(p.epgUrls.isEmpty())
    }

    @Test fun noExtraLimitsOnPlaylistFieldsOrResponseSize() = runTest {
        val name = "n".repeat(70000)
        val p = fetchJson("""{"schema_version":1,"status":"configured","playlist":{
            "id":"x","revision":1,"updated_at":"x","type":"xtream","name":"$name",
            "url":"https://[2001:db8::1]:8443/path?token=${"a".repeat(9000)}",
            "username":"","password":"","epg_urls":[${List(21) { "\"bare-guide.test\"" }.joinToString(",")}],
            "user_agent":"${"a".repeat(1025)}"}}""").playlist!!
        assertEquals(name, p.name); assertEquals(21, p.epgUrls.size)
        assertNull(p.username); assertNull(p.password)
    }

    @Test fun reportsExactFieldsWithoutEchoingInputAndRetainsParsingCause() = runTest {
        for ((field, fragment) in listOf(
            "playlist.url" to "", "playlist.revision" to "\"url\":\"http://example.test\",\"revision\":{},",
            "playlist.epg_urls" to "\"url\":\"http://example.test\",\"revision\":1,\"epg_urls\":[{}],"
        )) {
            try {
                fetchJson("""{"schema_version":1,"status":"configured","playlist":{
                    "id":"x","updated_at":"x","type":"m3u","password":"do-not-display",$fragment
                    "name":""${if (fragment.isEmpty()) ",\"revision\":1" else ""}}}""")
                fail("Expected field failure")
            } catch (e: RemoteResponseException) {
                assertEquals(field, e.field)
                assertFalse(e.toString().contains("do-not-display"))
                if (fragment.isNotEmpty()) assertNotNull(e.cause)
            }
        }
    }

}
