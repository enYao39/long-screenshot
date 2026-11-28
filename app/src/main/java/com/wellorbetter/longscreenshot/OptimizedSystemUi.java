package com.wellorbetter.longscreenshot;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.os.UserHandle;
import android.text.TextUtils;
import android.util.Log;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.Future;

import static com.wellorbetter.longscreenshot.ScrollScreenshotModule.SCREENSHOT;
import static com.wellorbetter.longscreenshot.ScrollScreenshotModule.SYSTEM_UI;
import static com.wellorbetter.longscreenshot.ScrollScreenshotModule.TAG;

/** Binds continuous capture to the SystemUI screenshot shelf's action model. */
final class OptimizedSystemUi {
    private static final int SCREENSHOT_TIMEOUT_MESSAGE = 2;

    private final ScrollScreenshotModule module;
    private final ClassLoader loader;
    private final Executor main = new Handler(Looper.getMainLooper())::post;
    private final ContinuousCapture.Access captureAccess;
    private final Method request;
    private final Method dismiss;
    private final Method connected;
    private final Method addListener;
    private final Method getActions;
    private final Method setActions;
    private final Method stopInput;
    private final Method allocate;
    private final Field actionsController;
    private final Field viewModel;
    private final Field actionsFlow;
    private final Field currentScreenshotId;
    private final Field scrollExecutor;
    private final Field lastRequest;
    private final Field lastResponse;
    private final Field contextField;
    private final Field nextId;
    private final Field buttonAppearance;
    private final Field buttonId;
    private final Field buttonClick;
    private final Field iconField;
    private final Field labelField;
    private final Field descriptionField;
    private final Class<?> function;
    private final Class<?> button;
    private final Object unit;
    private final Object allocator;
    private final Constructor<?> appearance;
    private ActiveCapture active;

    OptimizedSystemUi(ScrollScreenshotModule module, ClassLoader loader)
            throws ReflectiveOperationException {
        this.module = module;
        this.loader = loader;
        var controller = loader.loadClass(SCREENSHOT + "ScreenshotController");
        var actions = loader.loadClass(SCREENSHOT + "ScreenshotActionsController");
        var model = loader.loadClass(SCREENSHOT + "ui.viewmodel.ScreenshotViewModel");
        var style = loader.loadClass(SCREENSHOT + "ui.viewmodel.ActionButtonAppearance");
        var flow = loader.loadClass("kotlinx.coroutines.flow.StateFlowImpl");
        var executor = loader.loadClass(SCREENSHOT + "scroll.ScrollCaptureExecutor");
        var response = loader.loadClass("android.view.ScrollCaptureResponse");
        captureAccess = new ContinuousCapture.Access(loader);
        request = Reflect.method(controller, "access$requestScrollCapture", controller,
                UUID.class, UserHandle.class);
        dismiss = Reflect.method(controller, "finishDismiss");
        connected = Reflect.method(response, "isConnected");
        getActions = Reflect.method(flow, "getValue");
        setActions = Reflect.method(flow, "setValue", Object.class);
        stopInput = Reflect.method(loader.loadClass(SCREENSHOT + "ScreenshotShelfViewProxy"),
                "stopInputListening");
        actionsController = Reflect.property(controller, "actionsController");
        contextField = Reflect.property(controller, "context");
        scrollExecutor = Reflect.property(controller, "scrollCaptureExecutor");
        currentScreenshotId = Reflect.property(actions, "currentScreenshotId");
        viewModel = Reflect.property(actions, "viewModel");
        actionsFlow = Reflect.property(model, "_actions");
        lastRequest = Reflect.property(executor, "lastScrollCaptureRequest");
        lastResponse = Reflect.property(executor, "lastScrollCaptureResponse");
        addListener = Reflect.method(lastRequest.getType(), "addListener", Runnable.class, Executor.class);
        function = loader.loadClass("kotlin.jvm.functions.Function0");
        unit = Reflect.field(loader.loadClass("kotlin.Unit"), null, "INSTANCE");
        button = loader.loadClass(SCREENSHOT + "ui.viewmodel.ActionButtonViewModel");
        nextId = Reflect.property(button, "nextId");
        buttonAppearance = Reflect.property(button, "appearance");
        buttonId = Reflect.property(button, "id");
        buttonClick = Reflect.property(button, "onClicked");
        iconField = Reflect.property(style, "icon");
        labelField = Reflect.property(style, "label");
        descriptionField = Reflect.property(style, "description");
        appearance = style.getDeclaredConstructor(Drawable.class, CharSequence.class,
                CharSequence.class, boolean.class);
        appearance.setAccessible(true);

        // R8 inlined the button model constructor in this SystemUI APK.
        Class<?> unsafe = loader.loadClass("sun.misc.Unsafe");
        allocator = findAllocator(unsafe);
        allocate = Reflect.method(unsafe, "allocateInstance", Class.class);
    }

    private static Object findAllocator(Class<?> unsafe) throws ReflectiveOperationException {
        for (Field field : unsafe.getDeclaredFields()) {
            if (field.getType() == unsafe && Modifier.isStatic(field.getModifiers())) {
                field.setAccessible(true);
                return field.get(null);
            }
        }
        throw new NoSuchFieldException("Unsafe singleton");
    }

    void install() {
        module.hook(request).intercept(chain -> {
            Object host = chain.getArg(0);
            UUID id = (UUID) chain.getArg(1);
            UserHandle owner = (UserHandle) chain.getArg(2);
            if (active != null && !active.requestId().equals(id)) {
                active.capture().interruptForNewScreenshot();
            }
            Object result = chain.proceed();
            try {
                Object executor = scrollExecutor.get(host);
                Future<?> future = (Future<?>) lastRequest.get(executor);
                if (future != null) {
                    addListener.invoke(future,
                            (Runnable) () -> onScrollResponse(host, id, owner, executor, future), main);
                }
            } catch (ReflectiveOperationException | RuntimeException error) {
                ModuleOptions.issue("Could not observe SystemUI screenshot request", error);
            }
            return result;
        });
        Log.i(TAG, "Installed SystemUI screenshot hooks");
    }

    private void onScrollResponse(Object host, UUID id, UserHandle owner, Object executor, Future<?> future) {
        try {
            if (future.isCancelled() || future != lastRequest.get(executor)) return;
            Object response = future.get();
            if (response != null && response == lastResponse.get(executor)
                    && (boolean) connected.invoke(response)) {
                addButton(host, id, owner, response);
            }
        } catch (Exception error) {
            ModuleOptions.issue("Could not handle SystemUI scroll capture response", error);
        }
    }

    private void addButton(Object host, UUID id, UserHandle owner, Object response)
            throws ReflectiveOperationException {
        Object actions = actionsController.get(host);
        if (!id.equals(currentScreenshotId.get(actions))) return;
        Object flow = actionsFlow.get(viewModel.get(actions));
        List<?> original = (List<?>) getActions.invoke(flow);
        List<Object> updated = new ArrayList<>(original.size() + 1);
        Context context = (Context) contextField.get(host);
        String language = context.getResources().getConfiguration().getLocales().get(0).getLanguage();
        String label = "zh".equals(language) ? "滚动长截图" : "Scrolling screenshot";
        int nativeLabelId = context.getResources().getIdentifier("screenshot_scroll_label", "string", SYSTEM_UI);
        CharSequence nativeLabel = nativeLabelId == 0 ? null : context.getText(nativeLabelId);
        boolean replace = ModuleOptions.replaceNative();
        int nativePosition = -1;
        int modulePosition = -1;
        for (Object action : original) {
            Object style = buttonAppearance.get(action);
            if (iconField.get(style) instanceof ScrollButtonIcon) {
                if (modulePosition < 0) modulePosition = updated.size();
                continue;
            }
            CharSequence text = (CharSequence) labelField.get(style);
            CharSequence description = (CharSequence) descriptionField.get(style);
            boolean nativeScroll = nativeLabel != null && (TextUtils.equals(nativeLabel, text)
                    || TextUtils.equals(nativeLabel, description));
            if (!nativeScroll || !replace) updated.add(action);
            if (nativeScroll && nativePosition < 0) nativePosition = updated.size();
        }
        Object callback = Proxy.newProxyInstance(loader, new Class<?>[]{function},
                (proxy, method, args) -> switch (method.getName()) {
                    case "invoke" -> {
                        begin(host, id, owner, response);
                        yield unit;
                    }
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> label;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        Drawable icon = new ScrollButtonIcon(context.getResources().getDisplayMetrics().density);
        Object entry = allocate.invoke(allocator, button);
        int idValue = nextId.getInt(null);
        nextId.setInt(null, idValue + 1);
        buttonAppearance.set(entry, appearance.newInstance(icon, null, label, true));
        buttonId.setInt(entry, idValue);
        buttonClick.set(entry, callback);
        int position = nativePosition >= 0 ? nativePosition : modulePosition;
        updated.add(position < 0 ? updated.size() : position, entry);
        setActions.invoke(flow, updated);
        ModuleOptions.debug("Native scroll button matched=" + (nativePosition >= 0) + ", replace=" + replace);
        Log.i(TAG, "Added optimized scroll capture action");
    }

    private void begin(Object host, UUID id, UserHandle owner, Object response) {
        if (active != null) return;
        try {
            Object actions = actionsController.get(host);
            if (!id.equals(currentScreenshotId.get(actions))
                    || response != lastResponse.get(scrollExecutor.get(host))
                    || !(boolean) connected.invoke(response)) return;
            ContinuousCapture session = new ContinuousCapture(captureAccess, host, owner, response,
                    () -> close(host, actions, id));
            active = new ActiveCapture(id, session);
            session.start(stopInput, SCREENSHOT_TIMEOUT_MESSAGE);
        } catch (ContinuousCapture.TargetChangedException ignored) {
            ModuleOptions.debug("Ignoring an obsolete screenshot target");
        } catch (ReflectiveOperationException | RuntimeException error) {
            ModuleOptions.issue("Could not start continuous screenshot", error);
        }
    }

    private void close(Object host, Object actions, UUID id) {
        active = null;
        try {
            if (id.equals(currentScreenshotId.get(actions))) dismiss.invoke(host);
        } catch (ReflectiveOperationException | RuntimeException error) {
            ModuleOptions.issue("Could not close continuous screenshot shelf", error);
        }
    }

    private record ActiveCapture(UUID requestId, ContinuousCapture capture) {}
}
