use crate::{AppEntry, Launcher};
use jni::objects::JObject;
use jni::{JValue, JavaVM};
use rust_glass::Options;
use rust_glass::android_activity::AndroidApp;
use std::sync::{Arc, Mutex};
use std::time::Duration;

fn open(app: &AndroidApp, package: &str) {
    // SAFETY: android-activity keeps the VM and activity alive while we run.
    let vm = unsafe { JavaVM::from_raw(app.vm_as_ptr().cast()) };
    let out: Result<(), jni::errors::Error> = vm.attach_current_thread(|env| {
        // SAFETY: a global reference held by android-activity.
        let activity = unsafe { JObject::from_raw(env, app.activity_as_ptr().cast()) };
        let s = env.new_string(package)?;
        env.call_method(&activity, jni::jni_str!("openApp"), jni::jni_sig!("(Ljava/lang/String;)V"), &[JValue::Object(&s)])?;
        Ok(())
    });
    if let Err(e) = out {
        log::warn!("open {package}: {e}");
    }
}

#[unsafe(no_mangle)]
fn android_main(app: AndroidApp) {
    // LauncherActivity writes these before this library starts.
    let dir = app.internal_data_path().unwrap_or_default();
    let apps = std::fs::read_to_string(dir.join("apps.tsv"))
        .unwrap_or_default()
        .lines()
        .filter_map(|l| l.split_once('\t'))
        .map(|(package, name)| AppEntry {
            search: name.to_lowercase(),
            short: name.chars().take(11).collect(),
            package: package.into(),
            name: name.into(),
            icon: std::fs::read(dir.join(format!("{package}.rgba"))).unwrap_or_default(),
            image: None,
        })
        .collect();
    let dock = std::fs::read_to_string(dir.join("dock.tsv"))
        .unwrap_or_default()
        .lines()
        .map(String::from)
        .collect();
    let handle = app.clone();
    let prefs = dir.join("prefs.txt");
    let saved = std::fs::read_to_string(&prefs).unwrap_or_default();
    let status = dir.join("island.txt");
    let mut launcher = Launcher::new(
        apps,
        dock,
        saved,
        Box::new(move |p| open(&handle, p)),
        Box::new(move |s| {
            let _ = std::fs::write(&prefs, s);
        }),
    );
    launcher.set_library(&std::fs::read_to_string(dir.join("library.tsv")).unwrap_or_default());
    // A thread reads the status file, so the screen is drawn again only when
    // it changed. It ends when the launcher is gone.
    let text = Arc::new(Mutex::new(std::fs::read_to_string(&status).unwrap_or_default()));
    let weak = Arc::downgrade(&text);
    let photo = dir.join("wall_home.rgba");
    launcher.photo = Box::new(move || {
        let mut bytes = std::fs::read(&photo).ok()?;
        let side = |at: usize| Some(u32::from_le_bytes(bytes.get(at..at + 4)?.try_into().ok()?));
        let (w, h) = (side(0)?, side(4)?);
        let pixels = bytes.split_off(8);
        (w > 0 && h > 0 && pixels.len() == w as usize * h as usize * 4).then_some((w, h, pixels))
    });
    launcher.island.source = Box::new(move || text.lock().map(|t| t.clone()).unwrap_or_default());
    launcher.watch = Some(Box::new(move |waker| {
        std::thread::spawn(move || {
            while let Some(text) = weak.upgrade() {
                let now = std::fs::read_to_string(&status).unwrap_or_default();
                if let Ok(mut text) = text.lock()
                    && *text != now
                {
                    *text = now;
                    waker.wake();
                }
                drop(text);
                std::thread::sleep(Duration::from_millis(200));
            }
        });
    }));
    if let Err(e) = rust_glass::run(app, Options { render_scale: 0.67, ..Options::default() }, launcher) {
        log::error!("{e}");
    }
}
