package com.xujiayao.discord_mc_chat.utils;

import okhttp3.CacheControl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

import static com.xujiayao.discord_mc_chat.Constants.OK_HTTP_CLIENT;

/**
 * Executes HTTP requests with the shared DMCC client.
 *
 * @author Xujiayao
 */
public final class HttpUtils {

	private static final CacheControl NO_CACHE = new CacheControl.Builder()
			.noCache()
			.noStore()
			.maxAge(0, TimeUnit.SECONDS)
			.build();

	private HttpUtils() {
	}

	/** Throws on transport errors and unsuccessful HTTP responses. */
	public static String get(String url) throws IOException {
		return execute(OK_HTTP_CLIENT, new Request.Builder().url(url).build());
	}

	public static String getNoCache(String url) throws IOException {
		Request request = new Request.Builder()
				.url(url)
				.cacheControl(NO_CACHE)
				.build();

		return execute(OK_HTTP_CLIENT, request);
	}

	static String get(OkHttpClient client, String url) throws IOException {
		return execute(client, new Request.Builder().url(url).build());
	}

	private static String execute(OkHttpClient client, Request request) throws IOException {
		try (Response response = client.newCall(request).execute()) {
			if (!response.isSuccessful()) {
				throw new IOException("HTTP request failed with status code: " + response.code());
			}

			return response.body().string();
		}
	}
}
