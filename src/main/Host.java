package main;

import java.io.IOException;

import com.sun.net.httpserver.HttpServer;

import engine.data.util.ByteHelper;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.Map;
import java.util.Scanner;

public class Host implements AutoCloseable {
	
	private final ChunkedDB<User> users;
	private final ChunkedDB<Post>[] posts;
	private final ChunkedDB<User> verify;
	private final ChunkedDB<State> states;
	private final ChunkedDB<StringSerializeWrapper> gitIDs;
	private final HttpServer server;
	private int[] postnum = new int[5];

	@SuppressWarnings("resource")
	public Host(int port) throws IOException {
		User protoUser = new User("", "");
		Post protoPost = new Post(protoUser, "", "", "");
		
		this.posts = new ChunkedDB<Post>(-1, "", protoPost).getProtoArray(4);
		this.posts[0] = new ChunkedDB<>(512, "data/posts/official/", protoPost);
		this.posts[1] = new ChunkedDB<>(512, "data/posts/main/", protoPost);
		this.posts[2] = new ChunkedDB<>(512, "data/posts/politics/", protoPost);
		this.posts[3] = new ChunkedDB<>(512, "data/posts/help/", protoPost);
		this.posts[4] = new ChunkedDB<>(512, "data/posts/secret/", protoPost);
		
		this.users = new ChunkedDB<>(128, "data/users/", protoUser);
		this.gitIDs = new ChunkedDB<>(128, "data/links/github/", new StringSerializeWrapper(""));
		this.verify = new ChunkedDB<>(64, "data/verify/users/", protoUser);
		this.states = new ChunkedDB<>(64, "data/verify/states/", new State(protoUser), protoUser);
		this.server = HttpServer.create(new InetSocketAddress(port), 0);
		
		if (Files.exists(Path.of("data/postnum.mdt"))) {
			try {this.postnum = new ByteHelper(Files.readAllBytes(Path.of("data/postnum.mdt"))).readIntArr();}
			catch(Exception e) {e.printStackTrace(); Files.write(Path.of("data/postnum.mdt"), ByteHelper.toBytes(this.postnum));}
		}
		
		this.server.createContext("/api/test", exchange -> {
			String response = "hello world";
			byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
			
			exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
			exchange.sendResponseHeaders(200, bytes.length);
			exchange.getResponseBody().write(bytes);
			exchange.close();
		});
		
		this.server.createContext("/api/users", exchange -> {
			String body = new String(exchange.getRequestBody().readNBytes(10000), StandardCharsets.UTF_8); 
			if (body.length() == 0) {body = exchange.getRequestURI().getQuery();}
			Map<String, String> params = this.getParams(body);
			String response = ""; int code = 409; User user;
			
			if (this.verifyReal(params.get("real"))) {
				if (!this.userExists(params) && params.containsKey("username") && params.containsKey("password")) {
					user = new User(params.get("username"), params.get("password"));
					this.verify.put(params.get("username"), user);
					State state = new State(user); this.states.put(state.getID(), state);
					response = state.getID(); code = 200;
				}
			}
			
			byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
			exchange.sendResponseHeaders(code, bytes.length);
			exchange.getResponseBody().write(bytes);
			exchange.close();
			
		});
		
		this.server.createContext("/api/github", exchange -> {
			String body = new String(exchange.getRequestBody().readNBytes(10000), StandardCharsets.UTF_8); 
			if (body.length() == 0) {body = exchange.getRequestURI().getQuery();}
			Map<String, String> params = this.getParams(body); 
			User user; int code = 500;
			
			try {
				String githubCode = params.get("code");
				State state = this.states.get(params.get("state"));
				
				user = state.getUser();
				
				final String clientID = "Ov23liQOvNxULB7rtaVH";
				String clientSecret = new String(Files.readAllBytes(Paths.get("gitsecret.txt")), StandardCharsets.UTF_8);
				
				String bodyGit =
					"client_id=" + URLEncoder.encode(clientID, StandardCharsets.UTF_8) +
					"&client_secret=" + URLEncoder.encode(clientSecret, StandardCharsets.UTF_8) +
					"&code=" + URLEncoder.encode(githubCode, StandardCharsets.UTF_8);
				
				HttpRequest request = HttpRequest.newBuilder()
					.uri(URI.create("https://github.com/login/oauth/access_token"))
					.header("Accept", "application/json")
					.header("Content-Type", "application/x-www-form-urlencoded")
					.POST(HttpRequest.BodyPublishers.ofString(bodyGit))
					.build();
				
				HttpClient client = HttpClient.newHttpClient();
				
				try {
					HttpResponse<String> responseGit = client.send(request, HttpResponse.BodyHandlers.ofString());
					if (responseGit.body().contains("\"access_token\"")) {
						String token = responseGit.body().split("\"access_token\":\"")[1].split("\"")[0];
						
						HttpRequest userRequest = HttpRequest.newBuilder()
							.uri(URI.create("https://api.github.com/user"))
							.header("Authorization", "Bearer " + token)
							.header("Accept", "application/vnd.github+json")
							.build();
						
						System.out.println("GITHUB CALLBACK");
	
						responseGit = client.send(userRequest, HttpResponse.BodyHandlers.ofString());
						
						System.out.println("GITHUB TOKEN RESPONSE");
						System.out.println(responseGit.statusCode());
						System.out.println(responseGit.body());
						
						user.setGithubID(responseGit.body().split("\"id\":")[1].split(",")[0]);
						
						 userRequest = HttpRequest.newBuilder()
							.uri(URI.create("https://api.github.com/user/emails"))
							.header("Authorization", "Bearer " + token)
							.header("Accept", "application/vnd.github+json")
							.build();
						 
						 System.out.println("GITHUB CALLBACK");
						 
						 responseGit = client.send(userRequest, HttpResponse.BodyHandlers.ofString());
						 String[] emails = responseGit.body().substring(1, responseGit.body().length() - 1).split("\\},\\{");
						 for (String i : emails) {
							 if (i.contains("\"primary\":true") && i.contains("\"verified\":true")) {
								 user.setEmail(i.split("\"email\":\"")[1].split("\"")[0]);
							 }
						 }
						 
						 this.verify.remove(user.getUsername());
						 this.states.remove(state.getID());
						 this.users.put(user.getUsername(), user);
						 this.gitIDs.put(user.getUsername(), new StringSerializeWrapper(user.getGithubID()));
						 System.out.println("Added " + user.getUsername() + " to users");
						 this.users.close();
						 
						 code = 302;
					}
				} 
				catch (InterruptedException e) {e.printStackTrace();}
			} catch(Exception e) {e.printStackTrace();}
			exchange.getResponseHeaders().set("Location", "https://mrduckytesla.com/");
			exchange.sendResponseHeaders(code, -1);
			exchange.close();
		});
		
		this.server.createContext("/api/login", exchange -> {
			String body = new String(exchange.getRequestBody().readNBytes(10000), StandardCharsets.UTF_8); 
			if (body.length() == 0) {body = exchange.getRequestURI().getQuery();}
			Map<String, String> params = this.getParams(body); 
			String response = ""; int code = 401; User user;
			
			if (this.verifyReal(params.get("real"))) {
				if (this.isAuthenticated(params) == null) {
					user = this.canLogIn(params);
					if (user != null) {
						user.createAuthKey();
						response = user.getUserAuth();
						users.put(user.getUsername(), user);
						code = 200;
					}
				} 
			}
			
			byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
			exchange.sendResponseHeaders(code, bytes.length);
			exchange.getResponseBody().write(bytes);
			exchange.close();
		});
		
		this.server.createContext("/api/auth", exchange -> {
			String body = new String(exchange.getRequestBody().readNBytes(10000), StandardCharsets.UTF_8); 
			if (body.length() == 0) {body = exchange.getRequestURI().getQuery();}
			Map<String, String> params = this.getParams(body);
			User user = this.isAuthenticated(params);
			
			exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
			exchange.sendResponseHeaders(user == null? 401 : 200, -1);
			exchange.close();
		});
		
		this.server.createContext("/api/post", exchange -> {
			String body = new String(exchange.getRequestBody().readNBytes(10000), StandardCharsets.UTF_8); 
			if (body.length() == 0) {body = exchange.getRequestURI().getQuery();}
			Map<String, String> params = this.getParams(body); 
			String response = ""; int code = 401; User user;
			
			try {
				if (this.verifyReal(params.get("real"))) {
					user = this.isAuthenticated(params);
					if (user != null) {
						String title = params.get("title"), content = params.get("content"), category = params.get("cat");
						if (title != null && content != null && category != null) {
							if (title.length() <= 100 && content.length() <= 1000) {
								int cat = Integer.parseInt(category);
								if (cat != 0 || user.getPowerLevel() > 0) {
									String id = String.valueOf(this.postnum[cat]++);
									this.posts[cat].put(id, new Post(user, title, content, this.posts[cat].getLocation()));
									Files.write(Path.of("data/postnum.mdt"), ByteHelper.toBytes(this.postnum));
									code = 200; response = id;
								}
							}
						} 
					} 
				} 
			} catch(Exception e) {e.printStackTrace();}
			
			byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
			exchange.sendResponseHeaders(code, bytes.length);
			exchange.getResponseBody().write(bytes);
			exchange.close();
		});
		
		this.server.createContext("/api/post/get", exchange -> {
			String body = new String(exchange.getRequestBody().readNBytes(10000), StandardCharsets.UTF_8); 
			if (body.length() == 0) {body = exchange.getRequestURI().getQuery();}
			Map<String, String> params = this.getParams(body); 
			String response = ""; int code = 401; // User user;
			
			try {
//				user = this.isAuthenticated(params);
//				if (user != null) {
					String id = params.get("num");
					String category = params.get("cat");
					if (id != null) {
						Post post = this.posts[Integer.parseInt(category)].get(id);
						if (post != null) {response = post.toString(); code = 200;} 
					}
//				} 
			} catch(Exception e) {e.printStackTrace();}
			
			byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
			exchange.sendResponseHeaders(code, bytes.length);
			exchange.getResponseBody().write(bytes);
			exchange.close();
		});
		
		this.server.createContext("/api/post/count", exchange -> {	
			String body = new String(exchange.getRequestBody().readNBytes(10000), StandardCharsets.UTF_8); 
			if (body.length() == 0) {body = exchange.getRequestURI().getQuery();}
			Map<String, String> params = this.getParams(body); 
			byte[] bytes = new byte[] {}; int code = 400; 
			
			String category = params.get("cat"); 

			try {
				if (category != null) {
					int cat = Integer.parseInt(category);
					if (cat >= 0 && cat < this.posts.length) {
						bytes = String.valueOf(this.postnum[cat]).getBytes(StandardCharsets.UTF_8);
						code = 200;
					}
				}
			} catch(Exception e) {e.printStackTrace();}
			
			exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
			exchange.sendResponseHeaders(code, bytes.length);
			exchange.getResponseBody().write(bytes);
			exchange.close();
		});
	}
	
	private User isAuthenticated(Map<String, String> params) {
		if (params.containsKey("authkey") && params.containsKey("username")) {
			User user;
			try {
				user = users.get(params.get("username"));
				if (user != null && user.authKeyMatch(params.get("authkey"))) {return user;}
			} catch (IOException e) {return null;}
		} return null;
	}
	
	private User canLogIn(Map<String, String> params) {
		if (params.containsKey("password") && params.containsKey("username")) {
			User user;
			try {
				user = users.get(params.get("username"));
				if (user != null && user.passwordsMatch(params.get("password"))) {return user;}
			} catch (IOException e) {return null;}
		} return null;
	}
	
	private boolean userExists(Map<String, String> params) {
		try {return params.containsKey("username") && (users.get(params.get("username")) != null || verify.get(params.get("username")) != null || gitIDs.get(params.get("username")) != null);} 
		catch (IOException e) {return false;}
	}
	
	private boolean verifyReal(String token) {
		try {
			String secret = new String(Files.readAllBytes(Paths.get("cldsecret.txt")),StandardCharsets.UTF_8);
			String body = "secret=" + URLEncoder.encode(secret, StandardCharsets.UTF_8) + "&response=" + URLEncoder.encode(token, StandardCharsets.UTF_8);
	
		    HttpRequest request = HttpRequest.newBuilder()
		    	.uri(URI.create("https://challenges.cloudflare.com/turnstile/v0/siteverify"))
		    	.header("Content-Type", "application/x-www-form-urlencoded")
		    	.POST(HttpRequest.BodyPublishers.ofString(body))
		    	.build();
	
			HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
			return response.body().contains("\"success\":true");
		} catch(Exception e) {return false;}
	}
	
	private Map<String, String> getParams(String body)  {
		try {
			String[] temp, split = body.split("&");
			Map<String, String> params = new HashMap<>();
			for (int i = 0; i < split.length; i++) {
				temp = split[i].split("=", 2);
				params.put(temp[0], URLDecoder.decode(temp[1], StandardCharsets.UTF_8));
			} return params;
		} catch(Exception e) {return new HashMap<>();}
	}
	
	public void start() {
		this.server.start();
	}
	
	@Override
	public void close() throws IOException {
		this.server.stop(0); this.users.close(); 
		this.verify.close(); this.states.close(); this.gitIDs.close();
		for (ChunkedDB<Post> p : this.posts) {p.close();}
		try {this.verify.emptyFolder();}
		catch(IOException e) {e.printStackTrace();}
		try {this.states.emptyFolder();}
		catch(IOException e) {e.printStackTrace();}
		Files.write(Path.of("data/postnum.mdt"), ByteHelper.toBytes(this.postnum));
	}

	public static void main(String[] args) {
		try {
			Host host = new Host(6767);
			
			host.start();
			
			
			Scanner scn = new Scanner(System.in);
			
			String cmd = scn.nextLine();
			while (!cmd.equalsIgnoreCase("stop")) {
				// Add more commands here
				cmd = scn.nextLine();
			}
			
			scn.close(); host.close();
		} 
		catch (IOException e) {e.printStackTrace();}
	}

}
