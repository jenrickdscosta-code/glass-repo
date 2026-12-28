//! A liquid glass launcher: home, apps and settings behind a glass dock.
use rust_glass::Quality;
use rust_glass::prelude::*;

mod art;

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

const ICON: u32 = 96;
const DOCK: [(Icon, &str); 3] = [(Icon::Home, "Home"), (Icon::Grid, "Apps"), (Icon::Gear, "Settings")];
/// The wallpaper is soft, so a small one looks the same and starts much sooner.
const WALL: (u32, u32) = (360, 780);

pub struct Launcher {
    apps: Vec<AppEntry>,
    query: String,
    tab: usize,
    wallpaper: usize,
    shown: Option<(usize, ImageId)>,
    appearance: usize,
    tint: Option<f32>,
    /// Sends "package" or "settings:" to Android.
    open: Box<dyn FnMut(&str)>,
    save: Box<dyn FnMut(String)>,
    saved: (usize, usize, Option<f32>),
}

impl Launcher {
    pub fn new(apps: Vec<AppEntry>, saved: String, open: Box<dyn FnMut(&str)>, save: Box<dyn FnMut(String)>) -> Self {
        let mut s = saved.split_whitespace();
        let wallpaper = s.next().and_then(|v| v.parse().ok()).unwrap_or(0).min(art::WALLPAPERS.len() - 1);
        let appearance = s.next().and_then(|v| v.parse().ok()).unwrap_or(0).min(2);
        let tint = s.next().and_then(|v| v.parse().ok());
        Self {
            apps, query: String::new(), tab: 0, wallpaper, shown: None, appearance, tint,
            open, save, saved: (wallpaper, appearance, tint),
        }
    }

    fn background(&mut self, ctx: &mut Context) {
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
            _ => art::WALLPAPERS[self.wallpaper].dark,
        };
        if let Some((_, image)) = self.shown {
            let uv = Rect::from_min_size(vec2(0.0, 0.0), vec2(1.0, 1.0));
            let screen = ctx.screen;
            ctx.background().image(screen, 0.0, image, uv, Color::WHITE);
        }
    }

    /// A grid of apps. Tiles are flat fills, not glass: glass is by far the
    /// most costly thing to draw. Tiles off screen are not drawn at all.
    fn grid(&mut self, ui: &mut Ui, shown: &[usize]) {
        for row in shown.chunks(3) {
            ui.horizontal(|ui| {
                let w = (ui.available_width() - 2.0 * ui.spacing) / 3.0;
                for &i in row {
                    let a = &self.apps[i];
                    let cell = ui.allocate_response(vec2(w, 100.0), Sense::Click);
                    let r = cell.rect;
                    if cell.clicked() {
                        (self.open)(&a.package);
                    }
                    if r.max.y < ui.clip.min.y || r.min.y > ui.clip.max.y {
                        continue;
                    }
                    let x = (r.min.x + r.max.x) / 2.0;
                    let text = ui.layout_text(&a.short, &TextStyle::new(12.0));
                    let color = ui.ctx.theme.text_color();
                    let fill = if ui.ctx.theme.dark { Color::BLACK } else { Color::WHITE };
                    let mut p = ui.painter();
                    p.fill(r, Corner::Radius(26.0), Color { a: 0.35, ..fill });
                    if let Some(img) = a.image {
                        let uv = Rect::from_min_size(vec2(0.0, 0.0), vec2(1.0, 1.0));
                        let icon = Rect::from_min_size(vec2(x - 28.0, r.min.y + 12.0), vec2(56.0, 56.0));
                        p.image(icon, 14.0, img, uv, Color::WHITE);
                    }
                    let label = Rect::from_min_size(vec2(r.min.x, r.min.y + 74.0), vec2(w, 18.0));
                    p.text_centered(label, &text, color, 1.0);
                }
            });
        }
    }

    fn home(&mut self, ui: &mut Ui) {
        ui.heading("Home");
        let first: Vec<usize> = (0..self.apps.len().min(9)).collect();
        self.grid(ui, &first);
    }

    fn apps(&mut self, ui: &mut Ui) {
        ui.add(TextEdit::new(&mut self.query).hint("Search apps"));
        let q = self.query.to_lowercase();
        let shown: Vec<usize> =
            (0..self.apps.len()).filter(|&i| self.apps[i].search.contains(&q)).collect();
        self.grid(ui, &shown);
    }

    fn settings(&mut self, ui: &mut Ui) {
        ui.heading("Appearance");
        ui.label("Glass: clear to tinted");
        let mut tint = ui.ctx.theme.glass_tint;
        if ui.slider(&mut tint, 0.0..=1.0).changed() {
            self.tint = Some(tint);
            ui.ctx.theme.glass_tint = tint;
        }
        let width = ui.available_width();
        ui.add(Segmented::new(&mut self.appearance, &["Auto", "Light", "Dark"]).width(width));
        ui.label("Wallpaper");
        let names: Vec<&str> = art::WALLPAPERS.iter().map(|w| w.name).collect();
        ComboBox::new(&mut self.wallpaper, &names).width(width).show(ui);
        if ui.button("Phone settings").clicked() {
            (self.open)("settings:");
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
        for a in &mut self.apps {
            if a.icon.len() == (ICON * ICON * 4) as usize {
                a.image = Some(ctx.add_image(ICON, ICON, std::mem::take(&mut a.icon)));
            }
        }
    }

    fn update(&mut self, ctx: &mut Context, _: &FrameInfo) {
        let safe = ctx.safe_area;
        self.background(ctx);
        let mut area = safe.shrink(16.0);
        area.max.y -= 84.0;
        region(ctx, "page", area, |ui| {
            let id = ["home", "apps", "settings"][self.tab.min(2)];
            ScrollArea::new().id(id).hide_bars().show(ui, |ui| match self.tab {
                0 => self.home(ui),
                1 => self.apps(ui),
                _ => self.settings(ui),
            });
        });
        let center = vec2((safe.min.x + safe.max.x) / 2.0, safe.max.y - 42.0);
        TabBar::new(&mut self.tab, &DOCK).max_width(safe.width() - 24.0).show_at(ctx, Id::new("dock"), center);
        let now = (self.wallpaper, self.appearance, self.tint);
        if now != self.saved {
            self.saved = now;
            let tint = self.tint.map(|t| t.to_string()).unwrap_or_default();
            (self.save)(format!("{} {} {tint}", self.wallpaper, self.appearance));
        }
    }
}

#[cfg(target_os = "android")]
mod android;
