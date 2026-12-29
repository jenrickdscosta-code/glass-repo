//! A Dynamic Island around the camera hole: what is playing and the battery.
//! Tap it to open it, tap anywhere else to close it.
use rust_glass::input::Input;
use rust_glass::prelude::*;

use crate::AppEntry;

/// The names of the styles in settings, in the order of [`Island::style`].
pub const STYLES: [&str; 3] = ["Liquid Glass", "Black", "Off"];
const BLACK: usize = 1;
const OFF: usize = 2;

#[derive(Default, PartialEq)]
struct Media {
    playing: bool,
    package: String,
    title: String,
    artist: String,
}

pub struct Island {
    /// Index into [`STYLES`].
    pub style: usize,
    /// Reads what Android last wrote: lines of tab separated fields.
    pub source: Box<dyn FnMut() -> String>,
    /// The launcher may read what is playing.
    pub access: bool,
    /// The privacy screen is on, as Android last said.
    pub privacy: bool,
    /// A bank message waits. Only that is known here, never its words.
    bank: bool,
    media: Option<Media>,
    battery: Option<(u8, bool)>,
    expanded: bool,
    /// Where it was drawn last.
    pub rect: Rect,
    /// How often the phone was twisted and brought back, as last read. Each
    /// one opens the island, or closes it.
    twists: Option<u32>,
}

impl Island {
    pub fn new(style: usize) -> Self {
        Self {
            style: style.min(OFF),
            source: Box::new(String::new),
            access: false,
            privacy: false,
            bank: false,
            media: None,
            battery: None,
            expanded: false,
            rect: Rect::from_min_size(vec2(0.0, 0.0), vec2(0.0, 0.0)),
            twists: None,
        }
    }

    fn read(&mut self, ctx: &mut Context) {
        self.media = None;
        for line in (self.source)().lines() {
            let f: Vec<&str> = line.split('\t').collect();
            match f[..] {
                ["twist", count] => {
                    let count: u32 = count.parse().unwrap_or(0);
                    // The first read only notes the count.
                    if self.twists.is_some_and(|before| count > before) {
                        self.expanded = !self.expanded;
                        ctx.haptic(Feel::Tick);
                    }
                    self.twists = Some(count);
                }
                ["access", on] => self.access = on == "1",
                ["privacy", on] => self.privacy = on == "1",
                ["bank", waiting] => self.bank = waiting == "1",
                ["battery", level, charging] => {
                    self.battery = level.parse().ok().map(|l| (l, charging == "1"));
                }
                ["media", playing, package, title, artist] => {
                    self.media = Some(Media {
                        playing: playing == "1",
                        package: package.into(),
                        title: title.into(),
                        artist: artist.into(),
                    });
                }
                _ => {}
            }
        }
    }

    /// Returns `true` for a finger that is closing the open island, so what is
    /// under it does not react too.
    pub fn closing(&mut self, input: &Input) -> bool {
        if !self.expanded || !(input.down || input.released) || self.rect.contains(input.press_origin) {
            return false;
        }
        if input.released {
            self.expanded = false;
        }
        true
    }

    pub fn show(&mut self, ctx: &mut Context, apps: &[AppEntry], open: &mut dyn FnMut(&str), tap: bool) {
        self.read(ctx);
        if self.style == OFF {
            self.expanded = false;
            self.rect = Rect::from_min_size(vec2(0.0, 0.0), vec2(0.0, 0.0));
            return;
        }

        // In the middle of the status bar, where the camera hole is.
        let bar = ctx.safe_area.min.y - ctx.screen.min.y;
        let small = (bar - 6.0).clamp(28.0, 34.0);
        let top = ctx.screen.min.y + ((bar - small) / 2.0).max(3.0);
        let charging = self.battery.is_some_and(|b| b.1);
        let size = if self.expanded {
            let tall = if self.bank { 132.0 } else if self.media.is_some() { 168.0 } else { 92.0 };
            vec2(ctx.screen.width() - 24.0, tall)
        } else if self.bank || self.media.is_some() || charging {
            vec2(176.0, small)
        } else {
            vec2(96.0, small)
        };
        let spring = Tuning::new(0.32, 0.8);
        let w = ctx.animate(Id::new("island width"), size.x, spring);
        let h = ctx.animate(Id::new("island height"), size.y, spring).max(small);
        let middle = (ctx.screen.min.x + ctx.screen.max.x) / 2.0;
        let rect = Rect::from_min_size(vec2(middle - w / 2.0, top), vec2(w, h));
        self.rect = rect;

        let layer = ctx.layer(Id::new("island"), Order::Bar);
        let corner = Corner::Radius((h / 2.0).min(36.0));
        let black = self.style == BLACK;
        if black {
            ctx.painter(layer, Rect::EVERYTHING).fill(rect, corner, Color::BLACK);
        } else {
            let mut glass = Glass::new(rect, corner, ctx.theme.regular);
            ctx.prepare_glass(Id::new("island glass"), &mut glass, false);
            ctx.painter(layer, Rect::EVERYTHING).glass(&glass);
        }
        let ink = if black { Color::WHITE } else { ctx.theme.text_color() };

        // Android keeps touches on the status bar for itself, so the finger
        // target reaches a little below it.
        let mut target = rect;
        target.max.y = target.max.y.max(ctx.safe_area.min.y + 18.0);
        let body = ctx.interact(Id::new("island body"), target, Rect::EVERYTHING, layer, Sense::Click);
        ctx.access_label(Id::new("island body"), "Dynamic Island");
        let toggle = body.clicked() && tap;

        let app = self.media.as_ref().and_then(|m| apps.iter().find(|a| a.package == m.package));
        let art = app.and_then(|a| a.image);
        let uv = Rect::from_min_size(vec2(0.0, 0.0), vec2(1.0, 1.0));
        let level = self.battery.map(|b| format!("{}%", b.0)).unwrap_or_default();

        if !self.expanded {
            // Content sits at both ends and leaves the middle to the camera.
            let y = rect.min.y + h / 2.0;
            let left = vec2(rect.min.x + small / 2.0 + 2.0, y);
            let right = rect.max.x - small / 2.0 - 4.0;
            if self.bank {
                let text = ctx.text.layout("Hidden", &TextStyle::new(13.0).weight(Weight::Semibold));
                let at = Rect::from_center_size(vec2(right - 14.0, y), text.size);
                let mut p = ctx.painter(layer, Rect::EVERYTHING);
                p.icon(left, 17.0, Icon::Bell, ink);
                p.text_centered(at, &text, ink, 1.0);
            } else if let Some(m) = &self.media {
                let playing = m.playing;
                let mut p = ctx.painter(layer, Rect::EVERYTHING);
                match art {
                    Some(image) => {
                        let r = Rect::from_center_size(left, vec2(small - 10.0, small - 10.0));
                        p.image(r, 6.0, image, uv, Color::WHITE);
                    }
                    None => p.icon(left, 17.0, Icon::Music, ink),
                }
                p.icon(vec2(right, y), 15.0, if playing { Icon::Pause } else { Icon::Play }, ink);
            } else if charging {
                let green = Color::rgb(0.2, 0.78, 0.35);
                let text = ctx.text.layout(&level, &TextStyle::new(13.0).weight(Weight::Semibold));
                let at = Rect::from_center_size(vec2(right - 6.0, y), text.size);
                let mut p = ctx.painter(layer, Rect::EVERYTHING);
                p.icon(left, 17.0, Icon::Flash, green);
                p.text_centered(at, &text, ink, 1.0);
            }
        } else if h > 80.0 {
            let power = match self.battery {
                Some((_, true)) => format!("Charging  {level}"),
                Some(_) => format!("Battery  {level}"),
                None => String::new(),
            };
            let small_text = TextStyle::new(13.0);
            let power = ctx.text.layout(&power, &small_text);
            if self.bank {
                let title = ctx.text.layout("Bank message hidden", &TextStyle::new(16.0).weight(Weight::Semibold));
                let action = ctx.text.layout("Open", &TextStyle::new(15.0).weight(Weight::Semibold));
                let row = |dy: f32, size: Vec2| Rect::from_center_size(vec2(middle, rect.min.y + dy), size);
                let button = row(92.0, vec2(132.0, 44.0));
                let id = Id::new("island open bank");
                let r = ctx.interact(id, button, Rect::EVERYTHING, layer, Sense::Click);
                ctx.access_label(id, "Open the bank message");
                if r.clicked() && tap {
                    open("bank:open");
                }
                let mut p = ctx.painter(layer, rect);
                p.text_centered(row(36.0, title.size), &title, ink, 1.0);
                p.fill(button, Corner::Capsule, ink.alpha(if r.held { 0.3 } else { 0.18 }));
                p.text_centered(row(92.0, action.size), &action, ink, 1.0);
            } else if let Some(m) = &self.media {
                let cut = |s: &str| s.chars().take(28).collect::<String>();
                let title = ctx.text.layout(&cut(&m.title), &TextStyle::new(16.0).weight(Weight::Semibold));
                let artist = ctx.text.layout(&cut(&m.artist), &small_text);
                let playing = m.playing;
                let x = rect.min.x + 20.0;
                {
                    let mut p = ctx.painter(layer, rect);
                    let cover = Rect::from_min_size(vec2(x, rect.min.y + 40.0), vec2(56.0, 56.0));
                    match art {
                        Some(image) => p.image(cover, 13.0, image, uv, Color::WHITE),
                        None => p.icon(cover.center(), 34.0, Icon::Music, ink),
                    }
                    p.text(vec2(x + 70.0, rect.min.y + 47.0), &title, ink);
                    p.text(vec2(x + 70.0, rect.min.y + 71.0), &artist, ink.alpha(0.7));
                    p.text(vec2(x, rect.min.y + 12.0), &power, ink.alpha(0.7));
                }
                let buttons = [
                    (Icon::Backward, "media:previous", "Previous"),
                    (if playing { Icon::Pause } else { Icon::Play }, "media:toggle", "Play or pause"),
                    (Icon::Forward, "media:next", "Next"),
                ];
                for (i, (icon, command, label)) in buttons.into_iter().enumerate() {
                    let at = vec2(middle + (i as f32 - 1.0) * 72.0, rect.min.y + 132.0);
                    let id = Id::new(("island button", i));
                    let hit = Rect::from_center_size(at, vec2(56.0, 48.0));
                    let r = ctx.interact(id, hit, Rect::EVERYTHING, layer, Sense::Click);
                    ctx.access_label(id, label);
                    if r.clicked() && tap {
                        open(command);
                    }
                    let color = if r.held { ink.alpha(0.5) } else { ink };
                    ctx.painter(layer, rect).icon(at, 26.0, icon, color);
                }
            } else {
                let none = ctx.text.layout("Nothing playing", &TextStyle::new(16.0).weight(Weight::Semibold));
                let mut p = ctx.painter(layer, rect);
                let row = |dy: f32, size: Vec2| Rect::from_center_size(vec2(middle, rect.min.y + dy), size);
                p.text_centered(row(38.0, none.size), &none, ink, 1.0);
                p.text_centered(row(64.0, power.size), &power, ink.alpha(0.7), 1.0);
            }
        }
        if toggle {
            self.expanded = !self.expanded;
            ctx.haptic(Feel::Tick);
            ctx.request_repaint();
        }
    }
}
