package emulator;

import net.java.games.input.Component;
import net.java.games.input.Controller;
import net.java.games.input.ControllerEnvironment;
import net.java.games.input.Event;
import net.java.games.input.Rumbler;
import com.sun.jna.Native;
import com.sun.jna.Structure;
import com.sun.jna.win32.StdCallLibrary;

import javax.microedition.lcdui.Canvas;
import java.io.FileWriter;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public class Controllers {
	private static final String DEBUG_LOG_PATH = "S:\\dev\\midp_project\\debug-b40659.log";
	private static final String DIRECT_INPUT_ENVIRONMENT_PLUGIN = "net.java.games.input.DirectInputEnvironmentPlugin";
	private static final String RAW_INPUT_ENVIRONMENT_PLUGIN = "net.java.games.input.RawInputEnvironmentPlugin";
	private static final String DEFAULT_CONTROLLER_ENVIRONMENT = "net.java.games.input.DefaultControllerEnvironment";
	private static final ArrayList controllers = new ArrayList();
	private static int count;
	private static boolean loaded;
	private static String[][] binds;
	private static boolean[][] arrowKeysState;
	private static String bind;
	private static float[][] axisState;
	private static int xinputControllerIndex = -1;
	private static int xinputUserIndex = -1;
	private static int xinputLastButtons;
	private static boolean xinputLastLeft;
	private static boolean xinputLastRight;
	private static boolean xinputLastUp;
	private static boolean xinputLastDown;
	private static XInputBackend xinputBackend;
	private static volatile boolean refreshInProgress;
	private static String lastBackendAttempt = "none";
	private static int lastDetectedControllers = 0;
	private static String lastInitError = "";

	private static final int AXIS_POV = -1;
	private static final int AXIS_X = 0;
	private static final int AXIS_Y = 1;
	private static final int AXIS_Z = 2;
	private static final int AXIS_RZ = 3;
	private static final int AXIS_RX = 4;
	private static final int AXIS_RY = 5;
	private static final int AXIS_POV_X = 6;
	private static final int AXIS_POV_Y = 7;

	public Controllers() {
		super();
	}

	private static void init() throws Exception {
		// #region agent log
		debugLog("run-1", "H2", "Controllers.java:init", "init.enter",
				"thread=" + Thread.currentThread().getName() + ", disable=" + Settings.disableControllers + ", loaded=" + Controllers.loaded);
		// #endregion
		if (Controllers.loaded) {
			return;
		}
		if (Settings.disableControllers) {
			Emulator.getEmulator().getLogStream().println("Controllers are disabled by settings.");
			return;
		}
		try {
			Controller[] controllers = getControllersWithFallback();
			ArrayList list = new ArrayList<Controller>();
			for (Controller controller : controllers) {
				// #region agent log
				debugLog("run-1", "H4", "Controllers.java:init", "controller.candidate",
						"name=" + controller.getName() + ", type=" + controller.getType());
				// #endregion
				String s = controller.getName();
				Controller.Type type = controller.getType();
				if (Controller.Type.KEYBOARD.equals(type) || Controller.Type.MOUSE.equals(type)) {
					// RawInput on Windows often exposes XInput pads as HID keyboard/mouse noise.
					// Keep only real game controllers from JInput and the native XInput virtual controller.
					continue;
				}
				if (s.toLowerCase().contains("tablet")
						|| s.contains("STAR")
						|| s.contains("Gaming Keyboard")
						|| s.contains("Gaming Mouse")
						|| s.contains("Microphone"))
					continue;
				list.add(controller);
				// #region agent log
				debugLog("run-1", "H4", "Controllers.java:init", "controller.accepted", "name=" + s + ", type=" + controller.getType());
				// #endregion
			}
			for (int size = list.size(), j = 0; j < size; ++j) {
				addController((Controller) list.get(j));
			}
			addXInputControllerIfPresent();
			Controllers.loaded = true;
		} catch (Throwable t) {
			cleanupJInputThreads();
			t.printStackTrace();
			throw new Exception("Failed to initialise controllers", t);
		}
	}

	private static Controller[] getControllersWithFallback() throws Exception {
		Throwable defaultFailure = null;
		String backend = resolveBackendMode();
		lastInitError = "";
		String[] order;
		if ("direct".equals(backend)) {
			order = new String[]{"direct"};
		} else if ("raw".equals(backend)) {
			order = new String[]{"raw"};
		} else if ("default".equals(backend)) {
			order = new String[]{"default"};
		} else {
			order = new String[]{"direct", "raw", "default"};
		}
		// #region agent log
		debugLog("run-1", "H1", "Controllers.java:getControllersWithFallback", "backend.order",
				"resolvedBackend=" + backend + ", order=" + joinOrder(order));
		// #endregion

		for (int i = 0; i < order.length; i++) {
			String mode = order[i];
			lastBackendAttempt = mode;
			try {
				ControllerEnvironment env = resolveEnvironmentWithTimeout(mode, Settings.controllerInitTimeoutMs);
				if (env == null) {
					log("Skipping unavailable jinput backend: " + mode);
					continue;
				}
				log("Trying jinput backend: " + mode);
				// #region agent log
				debugLog("run-1", "H1", "Controllers.java:getControllersWithFallback", "backend.try",
						"mode=" + mode + ", timeoutMs=" + Settings.controllerInitTimeoutMs);
				// #endregion
				Controller[] found = enumerateControllers(env, Settings.controllerInitTimeoutMs);
				lastDetectedControllers = found == null ? 0 : found.length;
				log("jinput backend '" + mode + "' initialized, controllers: " + found.length);
				// #region agent log
				debugLog("run-1", "H1", "Controllers.java:getControllersWithFallback", "backend.result",
						"mode=" + mode + ", found=" + lastDetectedControllers);
				// #endregion
				if (lastDetectedControllers == 0) {
					Emulator.getEmulator().getLogStream().println("[controller] backend '" + mode + "' returned 0 devices");
				}
				return found;
			} catch (Throwable t) {
				if (defaultFailure == null) defaultFailure = t;
				lastInitError = t.toString();
				// #region agent log
				debugLog("run-1", "H1", "Controllers.java:getControllersWithFallback", "backend.error",
						"mode=" + mode + ", error=" + t);
				// #endregion
				Emulator.getEmulator().getLogStream().println("jinput backend '" + mode + "' failed: " + t);
				cleanupJInputThreads();
			}
		}

		Settings.disableControllers = true;
		lastDetectedControllers = 0;
		// #region agent log
		debugLog("run-1", "H3", "Controllers.java:getControllersWithFallback", "disableControllers.set",
				"reason=all_backends_failed, lastError=" + lastInitError);
		// #endregion
		Emulator.getEmulator().getLogStream().println(
				"Controller init failed, switching to safe mode (-no-controllers).");
		if (defaultFailure instanceof Exception) {
			throw (Exception) defaultFailure;
		}
		throw new Exception("Failed to initialise controllers");
	}

	private static Controller[] enumerateControllers(final ControllerEnvironment env, int timeoutMs) throws Exception {
		if (timeoutMs <= 0) timeoutMs = 5000;
		ExecutorService executor = Executors.newSingleThreadExecutor(new ThreadFactory() {
			public Thread newThread(Runnable runnable) {
				Thread t = new Thread(runnable, "jinput-init");
				t.setDaemon(true);
				return t;
			}
		});
		try {
			Future<Controller[]> future = executor.submit(new Callable<Controller[]>() {
				public Controller[] call() {
					return env.getControllers();
				}
			});
			return future.get(timeoutMs, TimeUnit.MILLISECONDS);
		} catch (TimeoutException e) {
			throw new Exception("Controller init timeout after " + timeoutMs + "ms", e);
		} catch (ExecutionException e) {
			Throwable cause = e.getCause() == null ? e : e.getCause();
			throw new Exception("Controller init failed: " + cause, cause);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new Exception("Controller init interrupted", e);
		} finally {
			executor.shutdownNow();
		}
	}

	private static void addController(Controller controller) {
		Controller[] controllers = controller.getControllers();
		if (controllers.length == 0) {
			Emulator.getEmulator().getLogStream().println("Found controller: " + controller);
			Controllers.controllers.add(controller);
			++Controllers.count;
			return;
		}
		for (Controller value : controllers) {
			addController(value);
		}
	}

	public static int getControllersCount() {
		return Controllers.count;
	}

	public static Controller getController(int n) {
		return (Controller) Controllers.controllers.get(n);
	}

	private static void initBinds() {
		Controllers.binds = new String[Controllers.count][19];
		for (int i = 0; i < Controllers.count; ++i) {
			String name = ((Controller) controllers.get(i)).getName();
			Controllers.binds[i][0] = "0";
			Controllers.binds[i][1] = "1";
			Controllers.binds[i][2] = "2";
			Controllers.binds[i][3] = "3";
			Controllers.binds[i][4] = "4";
			Controllers.binds[i][5] = "5";
			Controllers.binds[i][6] = "6";
			Controllers.binds[i][7] = "7";
			Controllers.binds[i][8] = "8";
			Controllers.binds[i][9] = "12";
			Controllers.binds[i][10] = "13";
			Controllers.binds[i][11] = "14";
			Controllers.binds[i][12] = "UP";
			Controllers.binds[i][13] = "DOWN";
			Controllers.binds[i][14] = "LEFT";
			Controllers.binds[i][15] = "RIGHT";
			Controllers.binds[i][16] = "9";
			Controllers.binds[i][17] = "10";
			Controllers.binds[i][18] = "11";
			if (name.startsWith("XInput Controller")) {
				Controllers.binds[i][0] = "BACK";
				Controllers.binds[i][1] = "START";
				Controllers.binds[i][2] = "LS";
				Controllers.binds[i][3] = "RS";
				Controllers.binds[i][4] = "LB";
				Controllers.binds[i][5] = "RB";
				Controllers.binds[i][6] = "A";
				Controllers.binds[i][7] = "B";
				Controllers.binds[i][8] = "X";
				Controllers.binds[i][9] = "Y";
				Controllers.binds[i][10] = "LB";
				Controllers.binds[i][11] = "RB";
				Controllers.binds[i][16] = "A";
				Controllers.binds[i][17] = "B";
				Controllers.binds[i][18] = "X";
			}

			// TODO remove
			if (name.toLowerCase().contains("xbox") || name.toLowerCase().contains("x-box")) {
				Settings.controllerZMap = 5;
				Settings.controllerRZMap = 5;
			}

			if (Settings.controllerBinds.containsKey(name + ".0")) {
				for (int j = 0; j < 19; j++) {
					String s = Settings.controllerBinds.get(name + "." + j);
					if (s != null) Controllers.binds[i][j] = s;
				}
			}
		}
	}

	public static void bind(int controllerId, int n2, String s) {
		Controllers.binds[controllerId][n2] = s;
		try {
			Settings.controllerBinds.put(((Controller) controllers.get(controllerId)).getName() + "." + n2, s);
		} catch (Exception e) {
			e.printStackTrace();
		}
	}

	public static String getBind(int controllerId, int n2) {
		String s = Controllers.binds[controllerId][n2];
		if (s.startsWith("Axis")) {
			return s;
		}
		if (!s.isEmpty() && !s.equalsIgnoreCase("LEFT")
				&& !s.equalsIgnoreCase("RIGHT")
				&& !s.equalsIgnoreCase("UP")
				&& !s.equalsIgnoreCase("DOWN")) {
			s = "B_" + s;
		}
		return s;
	}

	private static int map(int n, String s) {
		int n2 = 0;
		while (n2 < 19 && !s.equalsIgnoreCase(Controllers.binds[n][n2]))
			++n2;
		if (n2 == 19) {
			return 10000;
		}
		return method747(KeyMapping.deviceKeycodes[n2]);
	}

	private static int method747(String s) {
		if (s == null || s.isEmpty() || (s = KeyMapping.replaceKey(Integer.parseInt(s))) == null)
			return 10000;
		return Integer.parseInt(s);
	}

	private static boolean bindChange(String aString1292) {
		Controllers.bind = aString1292;
		return Emulator.getEmulator().getProperty().updateController();
	}

	public static String method749() {
		return Controllers.bind;
	}

	public static void refresh(boolean b) {
		// #region agent log
		debugLog("run-1", "H2", "Controllers.java:refresh", "refresh.enter",
				"thread=" + Thread.currentThread().getName() + ", requested=" + b + ", disable=" + Settings.disableControllers);
		// #endregion
		if (refreshInProgress) {
			// #region agent log
			debugLog("run-1", "H5", "Controllers.java:refresh", "refresh.skip.inprogress",
					"thread=" + Thread.currentThread().getName());
			// #endregion
			return;
		}
		refreshInProgress = true;
		try {
		reset();
		if (b) {
			if (Settings.disableControllers) {
				// #region agent log
				debugLog("run-1", "H3", "Controllers.java:refresh", "refresh.skip.disabled", "skip=true");
				// #endregion
				return;
			}
			try {
				init();
				if (Controllers.count > 0) {
					Controllers.arrowKeysState = new boolean[Controllers.count][8];
					Controllers.axisState = new float[Controllers.count][8];
					initBinds();
				}
				lastDetectedControllers = Controllers.count;
				// #region agent log
				debugLog("run-1", "H4", "Controllers.java:refresh", "refresh.success",
						"count=" + Controllers.count + ", loaded=" + Controllers.loaded);
				// #endregion
			} catch (Exception ex) {
				lastInitError = ex.toString();
				// #region agent log
				debugLog("run-1", "H2", "Controllers.java:refresh", "refresh.error", "error=" + ex);
				// #endregion
				ex.printStackTrace();
				reset();
			}
		}
		} finally {
			refreshInProgress = false;
		}
	}

	private static ControllerEnvironment getDefaultEnvironment() throws Exception {
		if (Utils.isJava9()) {
			return ControllerEnvironment.getDefaultEnvironment();
		}
		Constructor<ControllerEnvironment> constructor = (Constructor<ControllerEnvironment>)
				Class.forName(DEFAULT_CONTROLLER_ENVIRONMENT).getDeclaredConstructors()[0];
		constructor.setAccessible(true);
		return constructor.newInstance();
	}

	private static ControllerEnvironment getEnvironmentForMode(String mode) throws Exception {
		if ("default".equals(mode)) {
			return getDefaultEnvironment();
		}
		if ("direct".equals(mode)) {
			return createEnvironment(DIRECT_INPUT_ENVIRONMENT_PLUGIN);
		}
		if ("raw".equals(mode)) {
			return createEnvironment(RAW_INPUT_ENVIRONMENT_PLUGIN);
		}
		return getDefaultEnvironment();
	}

	private static ControllerEnvironment resolveEnvironmentWithTimeout(final String mode, int timeoutMs) throws Exception {
		if (timeoutMs <= 0) timeoutMs = 5000;
		ExecutorService executor = Executors.newSingleThreadExecutor(new ThreadFactory() {
			public Thread newThread(Runnable runnable) {
				Thread t = new Thread(runnable, "jinput-env-init");
				t.setDaemon(true);
				return t;
			}
		});
		try {
			Future<ControllerEnvironment> future = executor.submit(new Callable<ControllerEnvironment>() {
				public ControllerEnvironment call() throws Exception {
					return getEnvironmentForMode(mode);
				}
			});
			return future.get(timeoutMs, TimeUnit.MILLISECONDS);
		} catch (TimeoutException e) {
			throw new Exception("Controller environment init timeout after " + timeoutMs + "ms for backend " + mode, e);
		} catch (ExecutionException e) {
			Throwable cause = e.getCause() == null ? e : e.getCause();
			if (cause instanceof Exception) throw (Exception) cause;
			throw new Exception("Controller environment init failed: " + cause, cause);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new Exception("Controller environment init interrupted", e);
		} finally {
			executor.shutdownNow();
		}
	}

	private static ControllerEnvironment createEnvironment(String className) {
		try {
			Constructor constructor = Class.forName(className).getDeclaredConstructors()[0];
			constructor.setAccessible(true);
			return (ControllerEnvironment) constructor.newInstance();
		} catch (ClassNotFoundException ignored) {
		} catch (InstantiationException ignored) {
		} catch (IllegalAccessException ignored) {
		} catch (InvocationTargetException ignored) {
		}
		return null;
	}

	private static String resolveBackendMode() {
		String fromProp = System.getProperty("kemulator.controller.backend");
		if (fromProp != null && fromProp.length() > 0) {
			return fromProp.trim().toLowerCase();
		}
		if (Settings.controllerBackend == null || Settings.controllerBackend.length() == 0) {
			return "auto";
		}
		return Settings.controllerBackend.trim().toLowerCase();
	}

	public static String getLastInitStatus() {
		String error = (lastInitError == null || lastInitError.length() == 0) ? "none" : lastInitError;
		return "backend=" + lastBackendAttempt + ", found=" + lastDetectedControllers + ", error=" + error;
	}

	private static void log(String message) {
		if (Settings.controllerVerbose || Boolean.getBoolean("kemulator.controller.verbose")) {
			Emulator.getEmulator().getLogStream().println("[controller] " + message);
		}
	}

	private static void reset() {
		Controllers.loaded = false;
		Controllers.controllers.clear();
		Controllers.count = 0;
		Controllers.arrowKeysState = null;
		Controllers.binds = null;
		lastDetectedControllers = 0;
		xinputControllerIndex = -1;
		xinputUserIndex = -1;
		xinputLastButtons = 0;
		xinputLastLeft = false;
		xinputLastRight = false;
		xinputLastUp = false;
		xinputLastDown = false;

		cleanupJInputThreads();
	}

	private static String joinOrder(String[] order) {
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < order.length; i++) {
			if (i > 0) sb.append(">");
			sb.append(order[i]);
		}
		return sb.toString();
	}

	private static void debugLog(String runId, String hypothesisId, String location, String message, String data) {
		try {
			String safeData = data == null ? "" : data.replace("\\", "\\\\").replace("\"", "\\\"");
			String safeMessage = message.replace("\\", "\\\\").replace("\"", "\\\"");
			String safeLocation = location.replace("\\", "\\\\").replace("\"", "\\\"");
			String line = "{\"sessionId\":\"b40659\",\"runId\":\"" + runId + "\",\"hypothesisId\":\"" + hypothesisId + "\",\"location\":\"" + safeLocation + "\",\"message\":\"" + safeMessage + "\",\"data\":{\"text\":\"" + safeData + "\"},\"timestamp\":" + System.currentTimeMillis() + "}";
			FileWriter fw = new FileWriter(DEBUG_LOG_PATH, true);
			fw.write(line);
			fw.write('\n');
			fw.close();
		} catch (Exception ignored) {
		}
	}

	private static void cleanupJInputThreads() {
		try {
			Set<Thread> threads = Thread.getAllStackTraces().keySet();
			for (Thread thread : threads) {
				if (thread.getClass().getName().equals("net.java.games.input.RawInputEventQueue$QueueThread")) {
					thread.interrupt();
					try {
						thread.join(500L);
					} catch (InterruptedException e) {
						thread.interrupt();
						Thread.currentThread().interrupt();
					}
				}
			}
		} catch (Exception ignored) {}
	}

	public static void poll() {
		if (!Controllers.loaded || Controllers.count == 0) {
			return;
		}
		for (int i = 0; i < Controllers.count; ++i) {
			if (i == xinputControllerIndex) {
				pollXInputController(i);
				continue;
			}
			Controller controller = getController(i);
			if (!controller.poll()) {
				continue;
			}
			Event event = new Event();
			while (controller.getEventQueue().getNextEvent(event)) {
				Component.Identifier identifier = event.getComponent().getIdentifier();
				String name = identifier.getName();
				float value = event.getValue();
				if (identifier instanceof Component.Identifier.Button) {
					int key = map(i, name);
					if (value == 1.0f) {
						if (bindChange(name) || key == 10000)
							continue;
						dispatchKeyEvent(key, true);
					} else if (key != 10000) {
						dispatchKeyEvent(key, false);
					}
				} else if (identifier.equals(Component.Identifier.Axis.POV)) {
					filter(i, value, AXIS_POV);
				} else {
					if (Math.abs(value) < 0.05f) {
						value = 0.0f;
					}
					if (name.equalsIgnoreCase("x")) {
						filter(i, value, AXIS_X);
						continue;
					}
					if (name.equalsIgnoreCase("y")) {
						filter(i, value, AXIS_Y);
						continue;
					}
					if (name.equalsIgnoreCase("z")) {
						filter(i, value, AXIS_Z);
						continue;
					}
					if (name.equalsIgnoreCase("rz")) {
						filter(i, value, AXIS_RZ);
						continue;
					}
					if (name.equalsIgnoreCase("rx")) {
						filter(i, value, AXIS_RX);
						continue;
					}
					if (name.equalsIgnoreCase("ry")) {
						filter(i, value, AXIS_RY);
						continue;
					}
				}
			}
		}
	}

	private static void addXInputControllerIfPresent() {
		try {
			if (xinputBackend == null) {
				xinputBackend = XInputBackend.create();
			}
			if (xinputBackend == null) {
				log("xinput backend unavailable (no dll loaded)");
				return;
			}
			int connected = xinputBackend.firstConnectedUser();
			if (connected < 0) {
				log("xinput probe finished: no connected controller in slots 0..3");
				return;
			}
			xinputUserIndex = connected;
			xinputControllerIndex = Controllers.count;
			addController(new VirtualController("XInput Controller " + connected, Controller.Type.GAMEPAD));
			Emulator.getEmulator().getLogStream().println("Found XInput controller at index " + connected);
		} catch (Throwable t) {
			Emulator.getEmulator().getLogStream().println("XInput init failed: " + t);
		}
	}

	private static void pollXInputController(int controllerIndex) {
		if (xinputBackend == null || xinputUserIndex < 0) return;
		XInputBackend.XInputState state = xinputBackend.getState(xinputUserIndex);
		if (state == null) {
			return;
		}
		int buttons = state.gamepad.wButtons & 0xFFFF;
		handleXInputButton(controllerIndex, buttons, XInputBackend.XINPUT_GAMEPAD_A, "A");
		handleXInputButton(controllerIndex, buttons, XInputBackend.XINPUT_GAMEPAD_B, "B");
		handleXInputButton(controllerIndex, buttons, XInputBackend.XINPUT_GAMEPAD_X, "X");
		handleXInputButton(controllerIndex, buttons, XInputBackend.XINPUT_GAMEPAD_Y, "Y");
		handleXInputButton(controllerIndex, buttons, XInputBackend.XINPUT_GAMEPAD_LEFT_SHOULDER, "LB");
		handleXInputButton(controllerIndex, buttons, XInputBackend.XINPUT_GAMEPAD_RIGHT_SHOULDER, "RB");
		handleXInputButton(controllerIndex, buttons, XInputBackend.XINPUT_GAMEPAD_BACK, "BACK");
		handleXInputButton(controllerIndex, buttons, XInputBackend.XINPUT_GAMEPAD_START, "START");
		handleXInputButton(controllerIndex, buttons, XInputBackend.XINPUT_GAMEPAD_LEFT_THUMB, "LS");
		handleXInputButton(controllerIndex, buttons, XInputBackend.XINPUT_GAMEPAD_RIGHT_THUMB, "RS");

		final int stickDead = 16000;
		boolean left = ((buttons & XInputBackend.XINPUT_GAMEPAD_DPAD_LEFT) != 0) || state.gamepad.sThumbLX < -stickDead;
		boolean right = ((buttons & XInputBackend.XINPUT_GAMEPAD_DPAD_RIGHT) != 0) || state.gamepad.sThumbLX > stickDead;
		boolean up = ((buttons & XInputBackend.XINPUT_GAMEPAD_DPAD_UP) != 0) || state.gamepad.sThumbLY > stickDead;
		boolean down = ((buttons & XInputBackend.XINPUT_GAMEPAD_DPAD_DOWN) != 0) || state.gamepad.sThumbLY < -stickDead;
		handleXInputDirectional(controllerIndex, "LEFT", left, xinputLastLeft);
		handleXInputDirectional(controllerIndex, "RIGHT", right, xinputLastRight);
		handleXInputDirectional(controllerIndex, "UP", up, xinputLastUp);
		handleXInputDirectional(controllerIndex, "DOWN", down, xinputLastDown);
		xinputLastLeft = left;
		xinputLastRight = right;
		xinputLastUp = up;
		xinputLastDown = down;
		xinputLastButtons = buttons;
	}

	private static void handleXInputButton(int controllerIndex, int buttons, int mask, String name) {
		boolean nowPressed = (buttons & mask) != 0;
		boolean wasPressed = (xinputLastButtons & mask) != 0;
		if (nowPressed == wasPressed) return;
		dispatchMappedInput(controllerIndex, name, nowPressed);
	}

	private static void handleXInputDirectional(int controllerIndex, String name, boolean nowPressed, boolean wasPressed) {
		if (nowPressed == wasPressed) return;
		dispatchMappedInput(controllerIndex, name, nowPressed);
	}

	private static void dispatchMappedInput(int controllerIndex, String inputName, boolean pressed) {
		int key = map(controllerIndex, inputName);
		if (pressed) {
			if (bindChange(inputName) || key == 10000) return;
			dispatchKeyEvent(key, true);
			return;
		}
		if (key != 10000) {
			dispatchKeyEvent(key, false);
		}
	}

	private static final class VirtualController implements Controller {
		private final String name;
		private final Controller.Type type;

		private VirtualController(String name, Controller.Type type) {
			this.name = name;
			this.type = type;
		}

		public Controller[] getControllers() { return new Controller[0]; }
		public Controller.Type getType() { return type; }
		public Component[] getComponents() { return new Component[0]; }
		public Component getComponent(Component.Identifier identifier) { return null; }
		public Rumbler[] getRumblers() { return new Rumbler[0]; }
		public boolean poll() { return true; }
		public void setEventQueueSize(int size) {}
		public net.java.games.input.EventQueue getEventQueue() { return null; }
		public Controller.PortType getPortType() { return Controller.PortType.UNKNOWN; }
		public int getPortNumber() { return 0; }
		public String getName() { return name; }
		public String toString() { return name; }
	}

	private static final class XInputBackend {
		private static final int ERROR_SUCCESS = 0;
		private static final int ERROR_DEVICE_NOT_CONNECTED = 1167;
		private static final int XINPUT_GAMEPAD_DPAD_UP = 0x0001;
		private static final int XINPUT_GAMEPAD_DPAD_DOWN = 0x0002;
		private static final int XINPUT_GAMEPAD_DPAD_LEFT = 0x0004;
		private static final int XINPUT_GAMEPAD_DPAD_RIGHT = 0x0008;
		private static final int XINPUT_GAMEPAD_START = 0x0010;
		private static final int XINPUT_GAMEPAD_BACK = 0x0020;
		private static final int XINPUT_GAMEPAD_LEFT_THUMB = 0x0040;
		private static final int XINPUT_GAMEPAD_RIGHT_THUMB = 0x0080;
		private static final int XINPUT_GAMEPAD_LEFT_SHOULDER = 0x0100;
		private static final int XINPUT_GAMEPAD_RIGHT_SHOULDER = 0x0200;
		private static final int XINPUT_GAMEPAD_A = 0x1000;
		private static final int XINPUT_GAMEPAD_B = 0x2000;
		private static final int XINPUT_GAMEPAD_X = 0x4000;
		private static final int XINPUT_GAMEPAD_Y = 0x8000;

		private interface XInputLib extends StdCallLibrary {
			int XInputGetState(int dwUserIndex, XInputState pState);
		}

		public static class XInputState extends Structure {
			public int dwPacketNumber;
			public XInputGamepad gamepad;

			protected java.util.List<String> getFieldOrder() {
				return java.util.Arrays.asList("dwPacketNumber", "gamepad");
			}
		}

		public static class XInputGamepad extends Structure {
			public short wButtons;
			public byte bLeftTrigger;
			public byte bRightTrigger;
			public short sThumbLX;
			public short sThumbLY;
			public short sThumbRX;
			public short sThumbRY;

			protected java.util.List<String> getFieldOrder() {
				return java.util.Arrays.asList("wButtons", "bLeftTrigger", "bRightTrigger", "sThumbLX", "sThumbLY", "sThumbRX", "sThumbRY");
			}
		}

		private final XInputLib lib;
		private final String loadedDll;

		private XInputBackend(XInputLib lib, String loadedDll) {
			this.lib = lib;
			this.loadedDll = loadedDll;
		}

		private static XInputBackend create() {
			String[] candidates = new String[]{"xinput1_4", "xinput1_3", "xinput9_1_0"};
			for (String candidate : candidates) {
				try {
					XInputLib lib = Native.load(candidate, XInputLib.class);
					log("xinput dll loaded: " + candidate);
					return new XInputBackend(lib, candidate);
				} catch (Throwable t) {
					log("xinput dll load failed: " + candidate + " (" + t.getClass().getSimpleName() + ")");
				}
			}
			return null;
		}

		private int firstConnectedUser() {
			for (int i = 0; i < 4; i++) {
				XInputProbeResult probe = probeState(i);
				log("xinput probe slot=" + i + ", rc=" + probe.returnCode + " (" + describeReturnCode(probe.returnCode) + ")");
				if (probe.state != null) return i;
			}
			return -1;
		}

		private XInputProbeResult probeState(int userIndex) {
			try {
				XInputState state = new XInputState();
				state.gamepad = new XInputGamepad();
				int res = lib.XInputGetState(userIndex, state);
				if (res == ERROR_SUCCESS) {
					return new XInputProbeResult(res, state);
				}
				return new XInputProbeResult(res, null);
			} catch (Throwable t) {
				log("xinput getState failed for slot=" + userIndex + " on " + loadedDll + ": " + t.getClass().getSimpleName());
				return new XInputProbeResult(-1, null);
			}
		}

		private XInputState getState(int userIndex) {
			return probeState(userIndex).state;
		}

		private String describeReturnCode(int rc) {
			if (rc == ERROR_SUCCESS) return "SUCCESS";
			if (rc == ERROR_DEVICE_NOT_CONNECTED) return "DEVICE_NOT_CONNECTED";
			if (rc < 0) return "EXCEPTION";
			return "UNKNOWN";
		}

		private static final class XInputProbeResult {
			private final int returnCode;
			private final XInputState state;

			private XInputProbeResult(int returnCode, XInputState state) {
				this.returnCode = returnCode;
				this.state = state;
			}
		}
	}

	private static void filter(int n, float f, int axis) {
		int mode = 0;
		switch (axis) {
			case AXIS_POV:
				filter(n, povX(f), AXIS_POV_X);
				filter(n, povY(f), AXIS_POV_Y);
				return;
			case AXIS_X:
				mode = Settings.controllerXMap;
				break;
			case AXIS_Y:
				mode = Settings.controllerYMap;
				break;
			case AXIS_Z:
				mode = Settings.controllerZMap;
				break;
			case AXIS_RX:
				mode = Settings.controllerRXMap;
				break;
			case AXIS_RY:
				mode = Settings.controllerRYMap;
				break;
			case AXIS_RZ:
				mode = Settings.controllerRZMap;
				break;
			case AXIS_POV_X:
				mode = Settings.controllerPovXMap;
				break;
			case AXIS_POV_Y:
				mode = Settings.controllerPovYMap;
				break;
		}
		if (Math.abs(f) <= Settings.axisFilter && Math.abs(axisState[n][axis]) <= Settings.axisFilter)
			return;
		switch (mode) {
			case 0: // ignore
				break;
			case 1: // map horizontal
				horizontal(n, f, true);
				break;
			case 2: // map vertical
				vertical(n, f, true);
				break;
			case 3: // direct horizontal
				horizontal(n, f, false);
				break;
			case 4: // direct vertical
				vertical(n, f, false);
				break;
			case 5: // map to button
				String name = null;
				switch (axis) {
					case AXIS_X:
						name = "Axis_X";
						break;
					case AXIS_Y:
						name = "Axis_Y";
						break;
					case AXIS_Z:
						name = "Axis_Z";
						break;
					case AXIS_RX:
						name = "Axis_RX";
						break;
					case AXIS_RY:
						name = "Axis_RY";
						break;
					case AXIS_RZ:
						name = "Axis_RZ";
						break;
					case AXIS_POV_X:
						name = "Axis_POV_X";
						break;
					case AXIS_POV_Y:
						name = "Axis_POV_Y";
						break;
					default:
						break;
				}
				int key = map(n, name);

				if (f >= Settings.axisThreshold) {
					if (bindChange(name)
							|| key == 10000
							|| axisState[n][axis] >= Settings.axisThreshold)
						break;

					dispatchKeyEvent(key, true);
				} else {
					if (axisState[n][axis] < Settings.axisThreshold
							|| key == 10000)
						break;

					dispatchKeyEvent(key, false);
				}
				break;
		}
		axisState[n][axis] = f;
	}

	private static void horizontal(int n, float f, boolean map) {
		if (Settings.controllerInverseHor) f = -f;
		if (map) {
			if (f <= -Settings.axisThreshold) {
				if (bindChange("LEFT")) return;
				if (Controllers.arrowKeysState[n][0])
					return;
				dispatchKeyEvent(map(n, "LEFT"), true);
				Controllers.arrowKeysState[n][0] = true;
			} else if (f >= Settings.axisThreshold) {
				if (bindChange("RIGHT")) return;
				if (Controllers.arrowKeysState[n][1])
					return;
				dispatchKeyEvent(map(n, "RIGHT"), true);
				Controllers.arrowKeysState[n][1] = true;
			} else if (Controllers.arrowKeysState[n][0]) {
				dispatchKeyEvent(map(n, "LEFT"), false);
				Controllers.arrowKeysState[n][0] = false;
			} else if (Controllers.arrowKeysState[n][1]) {
				dispatchKeyEvent(map(n, "RIGHT"), false);
				Controllers.arrowKeysState[n][1] = false;
			}
			return;
		}
		if (f <= -Settings.axisThreshold) {
			if (Controllers.arrowKeysState[n][4])
				return;
			dispatchKeyEvent(KeyMapping.getArrowKeyFromDevice(Canvas.LEFT), true);
			Controllers.arrowKeysState[n][4] = true;
		} else if (f >= Settings.axisThreshold) {
			if (Controllers.arrowKeysState[n][5])
				return;
			dispatchKeyEvent(KeyMapping.getArrowKeyFromDevice(Canvas.RIGHT), true);
			Controllers.arrowKeysState[n][5] = true;
		} else if (Controllers.arrowKeysState[n][4]) {
			dispatchKeyEvent(KeyMapping.getArrowKeyFromDevice(Canvas.LEFT), false);
			Controllers.arrowKeysState[n][4] = false;
		} else if (Controllers.arrowKeysState[n][5]) {
			dispatchKeyEvent(KeyMapping.getArrowKeyFromDevice(Canvas.RIGHT), false);
			Controllers.arrowKeysState[n][5] = false;
		}
	}

	private static void vertical(int n, float f, boolean map) {
		if (Settings.controllerInverseVer) f = -f;
		if (map) {
			if (f <= -Settings.axisThreshold) {
				if (bindChange("UP")) return;
				if (Controllers.arrowKeysState[n][2])
					return;
				dispatchKeyEvent(map(n, "UP"), true);
				Controllers.arrowKeysState[n][2] = true;
			} else if (f >= Settings.axisThreshold) {
				if (bindChange("DOWN")) return;
				if (Controllers.arrowKeysState[n][3])
					return;
				dispatchKeyEvent(map(n, "DOWN"), true);
				Controllers.arrowKeysState[n][3] = true;
			} else if (Controllers.arrowKeysState[n][2]) {
				dispatchKeyEvent(map(n, "UP"), false);
				Controllers.arrowKeysState[n][2] = false;
			} else if (Controllers.arrowKeysState[n][3]) {
				dispatchKeyEvent(map(n, "DOWN"), false);
				Controllers.arrowKeysState[n][3] = false;
			}
			return;
		}
		if (f <= -Settings.axisThreshold) {
			if (Controllers.arrowKeysState[n][6])
				return;
			dispatchKeyEvent(KeyMapping.getArrowKeyFromDevice(Canvas.UP), true);
			Controllers.arrowKeysState[n][6] = true;
		} else if (f >= Settings.axisThreshold) {
			if (Controllers.arrowKeysState[n][7])
				return;
			dispatchKeyEvent(KeyMapping.getArrowKeyFromDevice(Canvas.DOWN), true);
			Controllers.arrowKeysState[n][7] = true;
		} else if (Controllers.arrowKeysState[n][6]) {
			dispatchKeyEvent(KeyMapping.getArrowKeyFromDevice(Canvas.UP), false);
			Controllers.arrowKeysState[n][6] = false;
		} else if (Controllers.arrowKeysState[n][7]) {
			dispatchKeyEvent(KeyMapping.getArrowKeyFromDevice(Canvas.DOWN), false);
			Controllers.arrowKeysState[n][7] = false;
		}
	}
	
	private static void dispatchKeyEvent(int key, boolean state) {
		EventQueue queue = Emulator.getEventQueue();
		if (queue == null || key == 10000) return;
		
		if (state) {
			queue.keyPress(key);
		} else {
			queue.keyRelease(key);
		}
	}

	private static float povX(float n) {
		if (n == 0.875f || n == 0.125f || n == 1.0f) {
			return -1.0f;
		}
		if (n == 0.625f || n == 0.375f || n == 0.5f) {
			return 1.0f;
		}
		return 0.0f;
	}

	private static float povY(float n) {
		if (n == 0.875f || n == 0.625f || n == 0.75f) {
			return 1.0f;
		}
		if (n == 0.125f || n == 0.375f || n == 0.25f) {
			return -1.0f;
		}
		return 0.0f;
	}
}
