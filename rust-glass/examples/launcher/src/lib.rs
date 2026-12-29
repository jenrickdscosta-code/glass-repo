//! A liquid glass launcher. Home is in the middle: swipe left for the apps,
//! right to customize the glass.
use rust_glass::{Material, Quality};
use rust_glass::prelude::*;

mod art;
mod island;
pub use island::Island;

pub struct AppEntry {
    pub package: String,
    pub name: String,
    pub icon: Vec<u8>,
    pub image: Option<ImageId>,
    /// Lowercase name, so searching does not allocate for every app.
    pub search: String,
    /// The label, shortened once.
    pub short: String,
}

const ICON: u32 = 144;
// The pages from left to right.
const CUSTOMIZE: usize = 0;
const HOME: usize = 1;
const APPS: usize = 2;
/// How far a finger travels sideways to turn the page, in points.
const SWIPE: f32 = 60.0;
/// The wallpaper is soft, so a small one looks the same and starts much sooner.
const WALL: (u32, u32) = (360, 780);

/// A folder of the App Library, as positions in the list of apps.
struct Folder {
    name: String,
    apps: Vec<usize>,
}

/// A photo as width, height and RGBA pixels.
type Photo = (u32, u32, Vec<u8>);

pub struct Launcher {
    /// Reads the photo chosen for the home screen.
    pub photo: Box<dyn FnMut() -> Option<Photo>>,
    /// The photo on screen: which one, its image, its size and if it is dark.
    own: Option<(u64, Option<(ImageId, Vec2, bool)>)>,
    folders: Vec<Folder>,
    /// The folder shown in full.
    opened: Option<usize>,
    apps: Vec<AppEntry>,
    /// Packages shown in the dock on Home.
    dock: Vec<String>,
    query: String,
    page: usize,
    /// Controls that are dragged sideways: a finger that starts on one does
    /// not turn the page.
    controls: Vec<Rect>,
    /// The finger has not moved far enough to be anything but a tap.
    tap: bool,
    /// The glass as the theme made it, before the sliders.
    glass: Option<Material>,
    /// Strength of the blur and of the bend at the edges, 1 is unchanged.
    blur: f32,
    bend: f32,
    pub island: Island,
    /// Started once with a waker, to ask for a frame when the status changes.
    pub watch: Option<Box<dyn FnOnce(rust_glass::Waker)>>,
    /// How far a finger has pulled the page sideways.
    drag: f32,
    wallpaper: usize,
    shown: Option<(usize, ImageId)>,
    appearance: usize,
    tint: Option<f32>,
    /// Sends a package name to Android.
    open: Box<dyn FnMut(&str)>,
    save: Box<dyn FnMut(String)>,
    saved: String,
}

impl Launcher {
    pub fn new(apps: Vec<AppEntry>, dock: Vec<String>, saved: String, open: Box<dyn FnMut(&str)>, save: Box<dyn FnMut(String)>) -> Self {
        let mut s = saved.split_whitespace();
        let wallpaper = s.next().and_then(|v| v.parse().ok()).unwrap_or(0).min(art::WALLPAPERS.len() - 1);
        let appearance = s.next().and_then(|v| v.parse().ok()).unwrap_or(0).min(2);
        let tint = s.next().and_then(|v| v.parse().ok());
        let mut strength = || s.next().and_then(|v| v.parse().ok()).unwrap_or(1.0f32).clamp(0.0, 2.0);
        let (blur, bend) = (strength(), strength());
        let island = Island::new(s.next().and_then(|v| v.parse().ok()).unwrap_or(0));
        let mut launcher = Self {
            photo: Box::new(|| None), own: None,
            watch: None, drag: 0.0,
            folders: Vec::new(), opened: None,
            apps, dock, query: String::new(), page: HOME, controls: Vec::new(), tap: true, glass: None,
            blur, bend, island, wallpaper, shown: None, appearance, tint, open, save, saved: String::new(),
        };
        launcher.saved = launcher.preferences();
        launcher
    }

    /// Sets the App Library from lines of a folder name and its packages,
    /// separated by tabs.
    pub fn set_library(&mut self, library: &str) {
        self.folders = library
            .lines()
            .filter_map(|line| {
                let mut fields = line.split('\t');
                let name = fields.next()?.to_string();
                let apps: Vec<usize> =
                    fields.filter_map(|p| self.apps.iter().position(|a| a.package == p)).collect();
                (!apps.is_empty()).then_some(Folder { name, apps })
            })
            .collect();
    }

    fn preferences(&self) -> String {
        let tint = self.tint.map_or("-".into(), |t| t.to_string());
        let island = self.island.style;
        format!("{} {} {tint} {} {} {island}", self.wallpaper, self.appearance, self.blur, self.bend)
    }

    /// Turns the page when a finger lifts after a sideways swipe.
    fn swipe(&mut self, ctx: &mut Context) {
        let input = &ctx.input;
        let start = input.press_origin;
        let moved = input.pointer.map_or(Vec2::ZERO, |p| p - start);
        let sideways = moved.x.abs() > 2.0 * moved.y.abs() && !self.controls.iter().any(|r| r.contains(start));
        self.drag = 0.0;
        if input.pressed {
            self.tap = true;
        }
        if moved.length() > 12.0 && (input.down || input.released) {
            self.tap = false;
        }
        if self.island.closing(input) {
            self.tap = false;
            return;
        }
        // The page follows the finger, and resists past the first and last page.
        if input.down && sideways && moved.x.abs() > 12.0 {
            let end = (self.page == CUSTOMIZE && moved.x > 0.0) || (self.page == APPS && moved.x < 0.0);
            self.drag = if end { moved.x / 4.0 } else { moved.x };
        }
        if !input.released || !sideways || moved.x.abs() < SWIPE {
            return;
        }
        let next = if moved.x < 0.0 { (self.page + 1).min(APPS) } else { self.page.saturating_sub(1) };
        if next != self.page {
            self.page = next;
            ctx.set_focus(None);
        }
    }

    /// Loads the chosen photo when it changes.
    fn load_photo(&mut self, ctx: &mut Context) {
        let wanted = self.island.wall;
        if self.own.map_or(0, |o| o.0) == wanted {
            return;
        }
        if let Some((_, Some((old, ..)))) = self.own.take() {
            ctx.remove_image(old);
        }
        let loaded = (wanted != 0).then(|| (self.photo)()).flatten().map(|(w, h, pixels)| {
            // Text is white over a dark picture and black over a light one.
            let light: u64 = pixels.chunks_exact(4).step_by(97)
                .map(|p| (u64::from(p[0]) * 3 + u64::from(p[1]) * 6 + u64::from(p[2])) / 10)
                .sum();
            let dark = light / (pixels.len() as u64 / 4).div_ceil(97).max(1) < 120;
            (ctx.add_image(w, h, pixels), vec2(w as f32, h as f32), dark)
        });
        self.own = Some((wanted, loaded));
    }

    fn background(&mut self, ctx: &mut Context) {
        self.load_photo(ctx);
        if self.shown.map(|s| s.0) != Some(self.wallpaper) {
            if let Some((_, old)) = self.shown.take() {
                ctx.remove_image(old);
            }
            let pixels = art::WALLPAPERS[self.wallpaper].render(WALL.0, WALL.1);
            self.shown = Some((self.wallpaper, ctx.add_image(WALL.0, WALL.1, pixels)));
        }
        ctx.theme.dark = match self.appearance {
            1 => false,
            2 => true,
            _ => match self.own {
                Some((_, Some((.., dark)))) => dark,
                _ => art::WALLPAPERS[self.wallpaper].dark,
            },
        };
        if let Some((_, Some((image, size, _)))) = self.own {
            // Fills the screen, cutting the sides or the ends evenly.
            let screen = ctx.screen;
            let scale = (screen.width() / size.x).max(screen.height() / size.y);
            let part = vec2(screen.width() / (size.x * scale), screen.height() / (size.y * scale));
            let uv = Rect::from_min_size(vec2((1.0 - part.x) / 2.0, (1.0 - part.y) / 2.0), part);
            ctx.background().image(screen, 0.0, image, uv, Color::WHITE);
        } else if let Some((_, image)) = self.shown {
            let uv = Rect::from_min_size(vec2(0.0, 0.0), vec2(1.0, 1.0));
            let screen = ctx.screen;
            ctx.background().image(screen, 0.0, image, uv, Color::WHITE);
        }
    }

    /// A grid of apps as on an iPhone: four columns of icons with white
    /// labels. Icons off screen are not drawn at all.
    fn grid(&mut self, ui: &mut Ui, shown: &[usize]) {
        for row in shown.chunks(4) {
            ui.horizontal(|ui| {
                let w = (ui.available_width() - 3.0 * ui.spacing) / 4.0;
                for &i in row {
                    let a = &self.apps[i];
                    let cell = ui.allocate_response(vec2(w, 88.0), Sense::Click);
                    let r = cell.rect;
                    if cell.clicked() && self.tap {
                        (self.open)(&a.package);
                    }
                    if r.max.y < ui.clip.min.y || r.min.y > ui.clip.max.y {
                        continue;
                    }
                    let x = (r.min.x + r.max.x) / 2.0;
                    let text = ui.layout_text(&a.short, &TextStyle::new(12.0));
                    let mut p = ui.painter();
                    if let Some(img) = a.image {
                        let uv = Rect::from_min_size(vec2(0.0, 0.0), vec2(1.0, 1.0));
                        let size = 62.0f32.min(w);
                        let icon = Rect::from_min_size(vec2(x - size / 2.0, r.min.y + 4.0), vec2(size, size));
                        let tint = if cell.held { Color::gray(0.6) } else { Color::WHITE };
                        p.image(icon, size * 0.23, img, uv, tint);
                    }
                    let label = Rect::from_min_size(vec2(r.min.x, r.min.y + 69.0), vec2(w, 16.0));
                    // A soft shadow keeps white text readable on light wallpapers.
                    let shadow = Rect::from_min_size(label.min + vec2(0.0, 1.0), vec2(w, 16.0));
                    p.text_centered(shadow, &text, Color::black(0.45), 1.0);
                    p.text_centered(label, &text, Color::WHITE, 1.0);
                }
            });
        }
    }

    /// The iOS dock: up to four icons without labels on one glass panel.
    fn dock(&mut self, ctx: &mut Context, rect: Rect) {
        let layer = ctx.layer(Id::new("favourites"), Order::Bar);
        let mut glass = Glass::new(rect, Corner::Radius(34.0), ctx.theme.regular);
        ctx.prepare_glass(Id::new("favourites glass"), &mut glass, false);
        ctx.painter(layer, Rect::EVERYTHING).glass(&glass);
        // Four fixed places, with equal space around each icon.
        let size = 60.0f32.min((rect.width() - 40.0) / 4.0);
        let gap = (rect.width() - 4.0 * size) / 5.0;
        let apps = self.dock.iter().filter_map(|p| self.apps.iter().find(|a| &a.package == p));
        for (i, app) in apps.take(4).enumerate() {
            let min = vec2(rect.min.x + gap + i as f32 * (size + gap), rect.min.y + (rect.height() - size) / 2.0);
            let icon = Rect::from_min_size(min, vec2(size, size));
            let id = Id::new(("favourite", i));
            let response = ctx.interact(id, icon, Rect::EVERYTHING, layer, Sense::Click);
            if response.clicked() && self.tap {
                (self.open)(&app.package);
            }
            ctx.access_label(id, app.name.as_str());
            if let Some(image) = app.image {
                let uv = Rect::from_min_size(vec2(0.0, 0.0), vec2(1.0, 1.0));
                let tint = if response.held { Color::gray(0.6) } else { Color::WHITE };
                ctx.painter(layer, Rect::EVERYTHING).image(icon, size * 0.23, image, uv, tint);
            }
        }
    }

    fn home(&mut self, ui: &mut Ui) {
        // Five rows of the apps that are not in the dock already.
        let first: Vec<usize> = (0..self.apps.len())
            .filter(|&i| !self.dock.contains(&self.apps[i].package))
            .take(20)
            .collect();
        self.grid(ui, &first);
    }

    /// The iOS App Library: a search pill over two columns of glass folders.
    fn apps(&mut self, ui: &mut Ui) {
        let width = ui.available_width();
        let search = ui.add(TextEdit::new(&mut self.query).width(width));
        self.controls.push(search.rect);
        // The centred title stands in for the hint until there is typing.
        if self.query.is_empty() && !search.focused {
            let color = ui.ctx.theme.text_color().alpha(0.7);
            let text = ui.layout_text("App Library", &TextStyle::new(17.0));
            let c = search.rect.center();
            let mut p = ui.painter();
            p.icon(vec2(c.x - text.size.x / 2.0 - 8.0, c.y), 19.0, Icon::Search, color);
            let at = Rect::from_center_size(vec2(c.x + 12.0, c.y), text.size);
            p.text_centered(at, &text, color, 1.0);
        }
        if !self.query.is_empty() || self.folders.is_empty() {
            let q = self.query.to_lowercase();
            let shown: Vec<usize> =
                (0..self.apps.len()).filter(|&i| self.apps[i].search.contains(&q)).collect();
            self.grid(ui, &shown);
        } else if let Some(folder) = self.opened.and_then(|i| self.folders.get(i)) {
            let shown = folder.apps.clone();
            let back = format!("\u{2039}  {}", folder.name);
            if ui.button(&back).clicked() && self.tap {
                self.opened = None;
            }
            self.grid(ui, &shown);
        } else {
            for first in (0..self.folders.len()).step_by(2) {
                ui.horizontal(|ui| {
                    let w = (ui.available_width() - ui.spacing) / 2.0;
                    for i in first..(first + 2).min(self.folders.len()) {
                        self.folder(ui, i, w);
                    }
                });
            }
        }
    }

    /// One folder: four places. With more than four apps the last place holds
    /// small icons, and a tap on it shows the whole folder.
    fn folder(&mut self, ui: &mut Ui, index: usize, w: f32) {
        let cell = ui.allocate_response(vec2(w, w + 26.0), Sense::Hover);
        let r = cell.rect;
        if r.max.y < ui.clip.min.y || r.min.y > ui.clip.max.y {
            return;
        }
        let tile = Rect::from_min_size(r.min, vec2(w, w));
        // A flat frosted fill, not glass: eight glass tiles are too much for a
        // phone to scroll smoothly.
        let fill = if ui.ctx.theme.dark { Color::BLACK } else { Color::WHITE };
        ui.painter().fill(tile, Corner::Radius(32.0), fill.alpha(0.4));

        let (pad, gap) = (14.0, 12.0);
        let size = (w - 2.0 * pad - gap) / 2.0;
        let place = |k: usize, size: f32, gap: f32, from: Vec2| {
            let at = vec2((k % 2) as f32, (k / 2) as f32) * (size + gap);
            Rect::from_min_size(from + at, vec2(size, size))
        };
        let uv = Rect::from_min_size(vec2(0.0, 0.0), vec2(1.0, 1.0));
        let apps = &self.folders[index].apps;
        let many = apps.len() > 4;
        let mut show_all = false;
        for (k, &i) in apps.iter().take(if many { 3 } else { 4 }).enumerate() {
            let a = &self.apps[i];
            let icon = place(k, size, gap, tile.min + vec2(pad, pad));
            let response = ui.interact(ui.make_id(("folder app", index, k)), icon, Sense::Click);
            if response.clicked() && self.tap {
                (self.open)(&a.package);
            }
            if let Some(image) = a.image {
                let tint = if response.held { Color::gray(0.6) } else { Color::WHITE };
                ui.painter().image(icon, size * 0.23, image, uv, tint);
            }
        }
        if many {
            let cluster = place(3, size, gap, tile.min + vec2(pad, pad));
            show_all = ui.interact(ui.make_id(("folder more", index)), cluster, Sense::Click).clicked();
            let small = (size - 6.0) / 2.0;
            for (k, &i) in apps.iter().skip(3).take(4).enumerate() {
                if let Some(image) = self.apps[i].image {
                    ui.painter().image(place(k, small, 6.0, cluster.min), small * 0.23, image, uv, Color::WHITE);
                }
            }
        }

        let name = ui.layout_text(&self.folders[index].name, &TextStyle::new(13.0));
        let label = Rect::from_min_size(vec2(r.min.x, tile.max.y + 6.0), vec2(w, 18.0));
        let title = ui.interact(ui.make_id(("folder name", index)), label, Sense::Click);
        let mut p = ui.painter();
        p.text_centered(label.translate(vec2(0.0, 1.0)), &name, Color::black(0.45), 1.0);
        p.text_centered(label, &name, Color::WHITE, 1.0);
        if (show_all || title.clicked()) && self.tap {
            self.opened = Some(index);
        }
    }

    fn customize(&mut self, ui: &mut Ui) {
        ui.heading("Liquid Glass");
        let width = ui.available_width();
        ui.label("Clear to tinted");
        let mut tint = ui.ctx.theme.glass_tint;
        let response = ui.slider(&mut tint, 0.0..=1.0);
        self.controls.push(response.rect);
        if response.changed() {
            self.tint = Some(tint);
            ui.ctx.theme.glass_tint = tint;
        }
        ui.label("Blur");
        let response = ui.slider(&mut self.blur, 0.0..=2.0);
        self.controls.push(response.rect);
        ui.label("Edge bending");
        let response = ui.slider(&mut self.bend, 0.0..=2.0);
        self.controls.push(response.rect);
        let response = ui.add(Segmented::new(&mut self.appearance, &["Auto", "Light", "Dark"]).width(width));
        self.controls.push(response.rect);
        ui.label("Wallpaper");
        let names: Vec<&str> = art::WALLPAPERS.iter().map(|w| w.name).collect();
        ComboBox::new(&mut self.wallpaper, &names).width(width).show(ui);
        if ui.button("Reset glass").clicked() && self.tap {
            (self.blur, self.bend, self.tint) = (1.0, 1.0, None);
            ui.ctx.theme.glass_tint = rust_glass::Theme::DEFAULT_GLASS_TINT;
        }
        ui.heading("Dynamic Island");
        let response = ui.add(Segmented::new(&mut self.island.style, &island::STYLES).width(width));
        self.controls.push(response.rect);
        ui.heading("Your photos");
        if ui.button("Home screen photo").clicked() && self.tap {
            (self.open)("wall:home");
        }
        if ui.button("Lock screen photo").clicked() && self.tap {
            (self.open)("wall:lock");
        }
        if ui.button("Remove photos").clicked() && self.tap {
            (self.open)("wall:reset");
        }
        ui.heading("Lock screen");
        let state = if self.island.lock { "Turn off" } else { "Turn on" };
        if ui.button(state).clicked() && self.tap {
            (self.open)("lock:toggle");
        }
        if !self.island.access {
            ui.label("To show your music:");
            if ui.button("Allow notification access").clicked() && self.tap {
                (self.open)("notifications:");
            }
        }
    }

    /// Three dots that show which page this is.
    fn dots(&self, ctx: &mut Context, center: Vec2) {
        let layer = ctx.layer(Id::new("dots"), Order::Bar);
        let mut p = ctx.painter(layer, Rect::EVERYTHING);
        for i in CUSTOMIZE..=APPS {
            let at = center + vec2((i as f32 - HOME as f32) * 16.0, 0.0);
            let dot = Rect::from_center_size(at, vec2(8.0, 8.0));
            p.fill(dot, Corner::Capsule, Color::WHITE.alpha(if i == self.page { 1.0 } else { 0.45 }));
        }
    }
}

impl App for Launcher {
    fn setup(&mut self, ctx: &mut Context) {
        if let Some(t) = self.tint {
            ctx.theme.glass_tint = t;
        }
        // No shadows or edge effects: much less work for a weak GPU.
        ctx.quality = Quality::Low;
        if let Some(waker) = ctx.waker()
            && let Some(watch) = self.watch.take()
        {
            watch(waker);
        }
        for a in &mut self.apps {
            if a.icon.len() == (ICON * ICON * 4) as usize {
                a.image = Some(ctx.add_image(ICON, ICON, std::mem::take(&mut a.icon)));
            }
        }
    }

    fn update(&mut self, ctx: &mut Context, _: &FrameInfo) {
        let safe = ctx.safe_area;
        self.swipe(ctx);
        if self.page != APPS {
            self.opened = None;
        }
        let base = self.glass.get_or_insert_with(|| ctx.theme.regular.clone()).clone();
        ctx.theme.regular = base;
        ctx.theme.regular.blur *= self.blur;
        ctx.theme.regular.refraction *= self.bend;
        self.background(ctx);

        let min = vec2(safe.min.x + 10.0, safe.max.y - 102.0);
        let dock = Rect::from_min_size(min, vec2(safe.width() - 20.0, 92.0));
        let mut area = safe.shrink(16.0);
        // The dock is on Home, and on the customize page to preview the glass.
        area.max.y = if self.page == APPS { safe.max.y - 36.0 } else { dock.min.y - 30.0 };
        if self.page == APPS {
            self.dots(ctx, vec2((safe.min.x + safe.max.x) / 2.0, safe.max.y - 18.0));
        } else {
            self.dots(ctx, vec2((safe.min.x + safe.max.x) / 2.0, dock.min.y - 14.0));
            self.dock(ctx, dock);
        }

        // The page stays with a finger, and a new one slides in from where it
        // was let go.
        let target = self.page as f32 - self.drag / safe.width().max(1.0);
        let spring = Tuning::new(if self.drag == 0.0 { 0.3 } else { 0.06 }, 1.0);
        let at = ctx.animate(Id::new("turn"), target, spring);
        let shift = vec2((self.page as f32 - at) * safe.width(), 0.0);
        let area = Rect::from_min_size(area.min + shift, vec2(area.width(), area.height()));
        self.controls.clear();
        region(ctx, "page", area, |ui| {
            let id = ["customize", "home", "apps"][self.page];
            ScrollArea::new().id(id).hide_bars().show(ui, |ui| match self.page {
                CUSTOMIZE => self.customize(ui),
                HOME => self.home(ui),
                _ => self.apps(ui),
            });
        });

        self.island.show(ctx, &self.apps, &mut *self.open, self.tap);
        // A swipe that starts on the island does not turn the page.
        self.controls.push(self.island.rect);

        let now = self.preferences();
        if now != self.saved {
            self.saved = now.clone();
            (self.save)(now);
        }
    }
}

#[cfg(target_os = "android")]
mod android;
