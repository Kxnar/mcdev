//! `mcdev`: small verbs for a Minecraft started with dev.gradle. Each one sends a single request.

mod link;
mod mcp;
mod request;
mod run;

use clap::{Args, CommandFactory, FromArgMatches, Parser, Subcommand};
use link::{Cancel, Error, Images};
use request::*;
use run::Run;
use serde::de::DeserializeOwned;
use serde_json::{Value, json};
use std::io::{self, IsTerminal, Write};
use std::process::ExitCode;

#[derive(Parser)]
#[command(name = "mcdev", version, about = "Drive the Minecraft started from this Fabric checkout.", after_help = "\
Start a game first and leave it running:
  ./gradlew -I \"$MCDEV_HOME/dev.gradle\" runClient

Then, from the same checkout:
  mcdev wait ready
  mcdev setblock 0 65 2 minecraft:chest
  mcdev teleport 0.5 65 0.5
  mcdev interact 0 65 2
  mcdev wait screen minecraft:generic_9x3
  mcdev tree
  mcdev shot > chest.png

MCDEV_DIR, MCDEV_RUN and MCDEV_PROJECT select the run. They must match the game's.")]
struct Cli {
    /// Deadline, such as 500ms, 5s or 2m
    #[arg(long, global = true, value_parser = duration)]
    timeout: Option<u64>,
    #[command(subcommand)]
    verb: Verb,
}

#[derive(Args, Clone, Copy)]
struct Block {
    x: i32,
    y: i32,
    z: i32,
}

impl From<Block> for Pos {
    fn from(b: Block) -> Pos {
        [b.x, b.y, b.z]
    }
}

/// A position that may be left out
#[derive(Args)]
struct MaybeBlock {
    #[arg(num_args = 3, value_names = ["X", "Y", "Z"])]
    pos: Option<Vec<i32>>,
}

impl MaybeBlock {
    fn get(self) -> Option<Pos> {
        self.pos.and_then(|p| p.try_into().ok())
    }
}

/// `slot 3`, `widget 0`, `part example:toggle` or `xy 120 80`, in GUI coordinates from `tree`
#[derive(Args)]
struct Pointer {
    /// slot N, widget N, part ID or xy X Y
    #[arg(num_args = 1.., required = true)]
    at: Vec<String>,
    /// Revision from tree
    #[arg(long)]
    revision: i64,
}

#[derive(Args)]
struct Buttons {
    #[arg(long, value_parser = name::<Button>)]
    button: Option<Button>,
    /// Key to hold meanwhile, such as shift. Repeatable
    #[arg(long)]
    hold: Vec<String>,
}

#[derive(Subcommand)]
enum Verb {
    /// Read the game. Without a subcommand, a summary
    State {
        /// server (default) or client
        #[arg(long, global = true, value_parser = name::<Side>)]
        side: Option<Side>,
        /// Dimension ID. Defaults to the player's
        #[arg(long, global = true)]
        dimension: Option<String>,
        #[command(subcommand)]
        what: Option<What>,
    },
    /// Recent screen changes, block changes, pickups, damage and deaths
    Events {
        /// Only events after this cursor
        #[arg(long)]
        after: Option<String>,
        #[arg(long)]
        limit: Option<u32>,
        /// Print each new event on its own line until interrupted
        #[arg(long)]
        follow: bool,
    },
    /// List the open screen, or the tooltip under the pointer
    Tree {
        #[arg(value_parser = name::<TreeView>)]
        view: Option<TreeView>,
    },
    /// Turn the player: look YAW PITCH, look --at X Y Z, or look --entity UUID
    Look {
        #[arg(requires = "pitch", conflicts_with_all = ["at", "entity"])]
        yaw: Option<f32>,
        pitch: Option<f32>,
        #[arg(long, num_args = 3, value_names = ["X", "Y", "Z"])]
        at: Option<Vec<i32>>,
        #[arg(long, value_parser = name::<Face>, requires = "at")]
        face: Option<Face>,
        #[arg(long)]
        entity: Option<String>,
    },
    /// Hold a movement key: forward, back, left, right, jump or sneak
    Move {
        #[arg(value_parser = name::<Direction>)]
        direction: Direction,
        #[arg(long)]
        ticks: Option<u32>,
        #[arg(long)]
        sprint: bool,
    },
    /// Press use on whatever is under the crosshair
    Use {
        /// How long to hold it
        #[arg(long)]
        ticks: Option<u32>,
        #[arg(long)]
        hold: Vec<String>,
    },
    /// Press attack, optionally aiming at a block or entity first
    Attack {
        #[command(flatten)]
        pos: MaybeBlock,
        #[arg(long)]
        entity: Option<String>,
        #[arg(long)]
        ticks: Option<u32>,
        #[arg(long)]
        hold: Vec<String>,
    },
    /// Place the held block at a position, against a visible neighbour
    Place {
        #[command(flatten)]
        pos: Block,
        /// Face of the neighbour to click, such as up for the block below
        #[arg(long, value_parser = name::<Face>)]
        face: Option<Face>,
        #[arg(long)]
        hold: Vec<String>,
    },
    /// Aim at a reachable block or entity and press use
    Interact {
        #[command(flatten)]
        pos: MaybeBlock,
        #[arg(long)]
        entity: Option<String>,
        #[arg(long, value_parser = name::<Face>)]
        face: Option<Face>,
        #[arg(long)]
        hold: Vec<String>,
    },
    /// Press a key such as escape, e or f3, or a mapping such as key.inventory
    Key {
        key: String,
        #[arg(long)]
        ticks: Option<u32>,
        #[arg(long)]
        hold: Vec<String>,
        #[arg(long)]
        revision: Option<i64>,
    },
    /// Select a hotbar slot, 1 to 9
    Hotbar {
        #[arg(value_parser = clap::value_parser!(u8).range(1..=9))]
        slot: u8,
    },
    /// Click on the open screen: click slot 3 --revision 7
    Click {
        #[command(flatten)]
        at: Pointer,
        #[command(flatten)]
        buttons: Buttons,
        #[arg(long)]
        double: bool,
    },
    /// Type text into the open screen
    Type {
        text: String,
        #[arg(long)]
        revision: Option<i64>,
    },
    /// Move the pointer: hover slot 3 --revision 7
    Hover {
        #[command(flatten)]
        at: Pointer,
    },
    /// Drag: drag slot 3 slot 10 --revision 7, or drag xy 10 20 xy 80 20 --revision 7
    Drag {
        #[command(flatten)]
        at: Pointer,
        #[command(flatten)]
        buttons: Buttons,
    },
    /// Scroll the open screen, or the hotbar. Positive is up
    Scroll {
        amount: f64,
        /// slot N, widget N, part ID or xy X Y
        at: Vec<String>,
        #[arg(long)]
        revision: Option<i64>,
        #[arg(long)]
        hold: Vec<String>,
    },
    /// Mine a block with the held item
    Dig {
        #[command(flatten)]
        pos: Block,
        #[arg(long, value_parser = name::<Face>)]
        face: Option<Face>,
    },
    /// Walk straight to a position over clear terrain
    Goto {
        #[command(flatten)]
        pos: Block,
        #[arg(long)]
        sprint: bool,
    },
    /// Walk after an entity
    Follow {
        entity: String,
        #[arg(long)]
        ticks: Option<u32>,
        #[arg(long)]
        sprint: bool,
    },
    /// Run a Minecraft command: command "time set day"
    Command {
        #[arg(required = true, trailing_var_arg = true, allow_hyphen_values = true)]
        command: Vec<String>,
    },
    /// Move the player
    Teleport {
        x: f64,
        y: f64,
        z: f64,
        #[arg(long)]
        yaw: Option<f32>,
        #[arg(long)]
        pitch: Option<f32>,
        #[arg(long)]
        dimension: Option<String>,
    },
    /// Set a block: setblock 0 65 2 minecraft:chest[facing=north]
    Setblock {
        #[command(flatten)]
        pos: Block,
        block: String,
        #[arg(long)]
        dimension: Option<String>,
    },
    /// Give the player an item
    Give { item: String, count: Option<u32> },
    /// Save the test world
    Save,
    /// Save, shut the game down and wait until it is gone
    Stop,
    /// Wait for a condition
    Wait {
        #[command(subcommand)]
        what: Until,
    },
    /// Freeze server simulation
    Pause,
    /// Run exactly this many ticks while paused
    Step { ticks: u32 },
    /// Continue after pause
    Resume,
    /// Fast-forward: tick rate 200 --for 400
    Tick {
        #[command(subcommand)]
        what: TickVerb,
    },
    /// Write the next frame to stdout as a PNG
    Shot {
        /// Framebuffer pixels
        #[arg(long, num_args = 4, value_names = ["X", "Y", "WIDTH", "HEIGHT"])]
        crop: Option<Vec<u32>>,
    },
    /// Save consecutive frames as numbered PNGs and print their directory
    Capture {
        #[arg(long, default_value_t = 60)]
        frames: u32,
        #[arg(long, num_args = 4, value_names = ["X", "Y", "WIDTH", "HEIGHT"])]
        crop: Option<Vec<u32>>,
    },
    /// Move the view without the player
    Camera {
        #[command(subcommand)]
        what: Camera,
    },
    /// Show or hide entity hitboxes
    Hitboxes {
        #[command(flatten)]
        overlay: Overlay,
    },
    /// Show or hide chunk borders
    ChunkBorders {
        #[command(flatten)]
        overlay: Overlay,
    },
    /// Outline a block or entity for a while, or clear every outline
    Highlight {
        #[command(flatten)]
        pos: MaybeBlock,
        #[arg(long)]
        entity: Option<String>,
        #[arg(long, conflicts_with_all = ["pos", "entity"])]
        clear: bool,
        #[arg(long)]
        seconds: Option<f32>,
    },
    /// Apply an edited resource or data file to the running game
    Reload {
        #[command(subcommand)]
        what: Files,
    },
    /// Values a mod exposes: tweak list, tweak ID VALUE, tweak reset [ID]
    #[command(args_conflicts_with_subcommands = true, arg_required_else_help = true)]
    Tweak {
        #[command(subcommand)]
        what: Option<TweakVerb>,
        #[arg(requires = "value")]
        id: Option<String>,
        value: Option<String>,
    },
    /// Serve the same operations as MCP tools over stdio
    Mcp,
}

#[derive(Subcommand)]
enum What {
    Player,
    Block(Block),
    /// The player's inventory, or a container's
    Inventory {
        #[command(flatten)]
        pos: MaybeBlock,
    },
    Entity { uuid: String },
    /// What the crosshair is on
    Target,
    /// Biome, light, weather, redstone power and chunk status
    Environment {
        #[command(flatten)]
        pos: MaybeBlock,
    },
    /// Every block in a box, up to 4096
    Region { x1: i32, y1: i32, z1: i32, x2: i32, y2: i32, z2: i32 },
    /// Entities around the player
    Nearby {
        radius: Option<f64>,
        #[arg(long)]
        limit: Option<u32>,
    },
    /// Block entity data: nbt X Y Z, or nbt entity UUID
    Nbt { at: Vec<String> },
    /// Item components: components hand, or components slot N --revision R
    Components {
        at: Vec<String>,
        #[arg(long)]
        revision: Option<i64>,
    },
    /// Entries of a registry, or one of them
    Registry {
        registry: String,
        id: Option<String>,
        #[arg(long)]
        namespace: Option<String>,
        #[arg(long)]
        limit: Option<u32>,
    },
    Tag {
        registry: String,
        id: String,
        #[arg(long)]
        limit: Option<u32>,
    },
    Recipe { id: String },
    /// The client pack that supplies a file such as example:textures/block/lamp.png
    Resource { id: String },
    Performance,
}

#[derive(Subcommand)]
enum Until {
    /// The world is loaded and, on a client, the player can act
    Ready,
    /// A menu type, exact title or class from tree, or none
    Screen { screen: String },
    Block {
        #[command(flatten)]
        pos: Block,
        block: String,
        #[arg(long)]
        dimension: Option<String>,
    },
    /// The next event: screen, block, pickup, damage, death or any
    Event {
        event: Option<String>,
        /// Events kept since this cursor count too
        #[arg(long)]
        after: Option<String>,
    },
}

#[derive(Subcommand)]
enum TickVerb {
    /// Run --for ticks at up to this many per second
    Rate {
        rate: f32,
        #[arg(long = "for")]
        ticks: u32,
    },
}

#[derive(Subcommand)]
enum Camera {
    /// Circle around a block
    Orbit {
        #[command(flatten)]
        pos: Block,
        #[arg(long)]
        distance: Option<f32>,
        /// Degrees per second
        #[arg(long)]
        speed: Option<f32>,
        #[arg(long)]
        yaw: Option<f32>,
        #[arg(long)]
        pitch: Option<f32>,
        #[arg(long)]
        seconds: Option<f32>,
    },
    /// Hold a fixed view
    Pose {
        x: f64,
        y: f64,
        z: f64,
        yaw: f32,
        pitch: f32,
        #[arg(long)]
        seconds: Option<f32>,
    },
    /// Return to the player
    Reset,
}

#[derive(Args)]
struct Overlay {
    #[arg(value_parser = on_off, action = clap::ArgAction::Set)]
    on: bool,
    #[arg(long)]
    seconds: Option<f32>,
}

#[derive(Subcommand)]
enum Files {
    /// A client file, such as example:textures/block/lamp.png
    Assets { id: String },
    /// A server file, such as example:recipe/lamp.json
    Data { id: String },
}

#[derive(Subcommand)]
enum TweakVerb {
    List,
    Reset { id: Option<String> },
}

fn name<T: DeserializeOwned>(text: &str) -> Result<T, String> {
    serde_json::from_value(json!(text)).map_err(|e| e.to_string())
}

fn on_off(text: &str) -> Result<bool, String> {
    match text {
        "on" => Ok(true),
        "off" => Ok(false),
        _ => Err("expected on or off".into()),
    }
}

fn duration(text: &str) -> Result<u64, String> {
    let split = text.find(|c: char| c.is_ascii_alphabetic()).unwrap_or(text.len());
    let scale = match &text[split..] {
        "ms" => 1.0,
        "s" | "" => 1000.0,
        "m" => 60_000.0,
        _ => return Err("expected a number with ms, s or m".into()),
    };
    match text[..split].parse::<f64>() {
        Ok(n) if n > 0.0 && n * scale <= 3_600_000.0 => Ok((n * scale).ceil() as u64),
        _ => Err("expected a time between 1ms and 60m".into()),
    }
}

fn usage(message: impl Into<String>) -> Error {
    Error::new("bad_request", message)
}

enum Spot {
    Slot(i32),
    Widget(i32),
    Part(String),
    Xy([f64; 2]),
}

fn spots(words: &[String]) -> Result<Vec<Spot>, Error> {
    fn number<T: std::str::FromStr>(word: Option<&String>) -> Result<T, Error> {
        word.and_then(|w| w.parse().ok()).ok_or_else(|| usage("expected slot N, widget N, part ID or xy X Y"))
    }
    let mut out = vec![];
    let mut words = words.iter();
    while let Some(kind) = words.next() {
        out.push(match kind.as_str() {
            "slot" => Spot::Slot(number(words.next())?),
            "widget" => Spot::Widget(number(words.next())?),
            "part" => Spot::Part(number(words.next())?),
            "xy" => Spot::Xy([number(words.next())?, number(words.next())?]),
            _ => return Err(usage("expected slot N, widget N, part ID or xy X Y")),
        });
    }
    Ok(out)
}

fn put(act: &mut Act, words: &[String]) -> Result<(), Error> {
    let [spot] = spots(words)?.try_into().map_err(|_| usage("expected one of slot N, widget N, part ID or xy X Y"))?;
    match spot {
        Spot::Slot(n) => act.slot = Some(n),
        Spot::Widget(n) => act.widget = Some(n),
        Spot::Part(id) => act.part = Some(id),
        Spot::Xy(xy) => act.xy = Some(xy),
    }
    Ok(())
}

fn held(keys: Vec<String>) -> Option<Vec<String>> {
    (!keys.is_empty()).then_some(keys)
}

fn act(action: ActAction, fill: impl FnOnce(&mut Act)) -> Request {
    let mut act = Act { action: Some(action), ..Act::default() };
    fill(&mut act);
    Request::Act(act)
}

fn world(action: WorldAction, fill: impl FnOnce(&mut World)) -> Request {
    let mut world = World { action: Some(action), ..World::default() };
    fill(&mut world);
    Request::World(world)
}

fn wait(condition: WaitFor, fill: impl FnOnce(&mut Wait)) -> Request {
    let mut wait = Wait { condition: Some(condition), ..Wait::default() };
    fill(&mut wait);
    Request::Wait(wait)
}

fn shot(action: ShotAction, fill: impl FnOnce(&mut Shot)) -> Request {
    let mut shot = Shot { action: Some(action), ..Shot::default() };
    fill(&mut shot);
    Request::Shot(shot)
}

fn reload(action: ReloadAction, id: Option<String>, value: Option<Value>) -> Request {
    Request::Reload(Reload { action: Some(action), id, value, timeout_ms: None })
}

fn crop(values: Option<Vec<u32>>) -> Option<[u32; 4]> {
    values.and_then(|v| v.try_into().ok())
}

fn state(what: Option<What>, side: Option<Side>, dimension: Option<String>) -> Result<Request, Error> {
    let mut s = State { side, dimension, ..State::default() };
    s.target = Some(match what {
        None => StateTarget::Summary,
        Some(What::Player) => StateTarget::Player,
        Some(What::Target) => StateTarget::Target,
        Some(What::Performance) => StateTarget::Performance,
        Some(What::Block(pos)) => {
            s.pos = Some(pos.into());
            StateTarget::Block
        }
        Some(What::Inventory { pos }) => {
            s.pos = pos.get();
            StateTarget::Inventory
        }
        Some(What::Environment { pos }) => {
            s.pos = pos.get();
            StateTarget::Environment
        }
        Some(What::Entity { uuid }) => {
            s.uuid = Some(uuid);
            StateTarget::Entity
        }
        Some(What::Region { x1, y1, z1, x2, y2, z2 }) => {
            s.pos = Some([x1, y1, z1]);
            s.to = Some([x2, y2, z2]);
            StateTarget::Region
        }
        Some(What::Nearby { radius, limit }) => {
            s.radius = radius;
            s.limit = limit;
            StateTarget::Nearby
        }
        Some(What::Nbt { at }) => {
            if let [kind, uuid] = &at[..]
                && kind == "entity"
            {
                s.uuid = Some(uuid.clone());
            } else {
                let pos: Result<Vec<i32>, _> = at.iter().map(|w| w.parse()).collect();
                s.pos = Some(pos.ok().and_then(|p| p.try_into().ok()).ok_or_else(|| usage("expected nbt X Y Z or nbt entity UUID"))?);
            }
            StateTarget::Nbt
        }
        Some(What::Components { at, revision }) => {
            match &at.iter().map(String::as_str).collect::<Vec<_>>()[..] {
                [] | ["hand"] => {}
                ["slot", n] => s.slot = Some(n.parse().map_err(|_| usage("expected a slot number"))?),
                _ => return Err(usage("expected components hand or components slot N --revision R")),
            }
            s.revision = revision;
            StateTarget::Components
        }
        Some(What::Registry { registry, id, namespace, limit }) => {
            (s.registry, s.id, s.namespace, s.limit) = (Some(registry), id, namespace, limit);
            StateTarget::Registry
        }
        Some(What::Tag { registry, id, limit }) => {
            (s.registry, s.id, s.limit) = (Some(registry), Some(id), limit);
            StateTarget::Tag
        }
        Some(What::Recipe { id }) => {
            s.id = Some(id);
            StateTarget::Recipe
        }
        Some(What::Resource { id }) => {
            s.id = Some(id);
            StateTarget::Resource
        }
    });
    Ok(Request::State(s))
}

fn to_request(verb: Verb) -> Result<Request, Error> {
    Ok(match verb {
        Verb::State { what, side, dimension } => state(what, side, dimension)?,
        Verb::Events { after, limit, .. } => Request::State(State { target: Some(StateTarget::Events), after, limit, ..State::default() }),
        Verb::Tree { view } => Request::Tree(Tree { view, timeout_ms: None }),
        Verb::Look { yaw, pitch, at, face, entity } => act(ActAction::Look, |a| {
            (a.yaw, a.pitch, a.face, a.uuid) = (yaw, pitch, face, entity);
            a.pos = at.and_then(|p| p.try_into().ok());
        }),
        Verb::Move { direction, ticks, sprint } => act(ActAction::Move, |a| {
            (a.direction, a.ticks, a.sprint) = (Some(direction), ticks, sprint.then_some(true));
        }),
        Verb::Use { ticks, hold } => act(ActAction::Use, |a| (a.ticks, a.modifiers) = (ticks, held(hold))),
        Verb::Attack { pos, entity, ticks, hold } => act(ActAction::Attack, |a| {
            (a.pos, a.uuid, a.ticks, a.modifiers) = (pos.get(), entity, ticks, held(hold));
        }),
        Verb::Place { pos, face, hold } => act(ActAction::Place, |a| (a.pos, a.face, a.modifiers) = (Some(pos.into()), face, held(hold))),
        Verb::Interact { pos, entity, face, hold } => act(ActAction::Interact, |a| {
            (a.pos, a.uuid, a.face, a.modifiers) = (pos.get(), entity, face, held(hold));
        }),
        Verb::Key { key, ticks, hold, revision } => act(ActAction::Key, |a| {
            (a.key, a.ticks, a.modifiers, a.revision) = (Some(key), ticks, held(hold), revision);
        }),
        Verb::Hotbar { slot } => act(ActAction::Key, |a| a.key = Some(format!("key.hotbar.{slot}"))),
        Verb::Click { at, buttons, double } => {
            let mut a = Act { action: Some(ActAction::Click), revision: Some(at.revision), ..Act::default() };
            put(&mut a, &at.at)?;
            (a.button, a.modifiers, a.double) = (buttons.button, held(buttons.hold), double.then_some(true));
            Request::Act(a)
        }
        Verb::Type { text, revision } => act(ActAction::Type, |a| (a.text, a.revision) = (Some(text), revision)),
        Verb::Hover { at } => {
            let mut a = Act { action: Some(ActAction::Hover), revision: Some(at.revision), ..Act::default() };
            put(&mut a, &at.at)?;
            Request::Act(a)
        }
        Verb::Drag { at, buttons } => {
            let mut a = Act { action: Some(ActAction::Drag), revision: Some(at.revision), ..Act::default() };
            let [from, to] = spots(&at.at)?.try_into().map_err(|_| usage("expected where to drag from and to, such as slot 3 slot 10"))?;
            match from {
                Spot::Slot(n) => a.slot = Some(n),
                Spot::Xy(xy) => a.xy = Some(xy),
                Spot::Widget(_) | Spot::Part(_) => return Err(usage("drag between slots or xy coordinates")),
            }
            match to {
                Spot::Slot(n) => a.to_slot = Some(n),
                Spot::Xy(xy) => a.to_xy = Some(xy),
                Spot::Widget(_) | Spot::Part(_) => return Err(usage("drag between slots or xy coordinates")),
            }
            (a.button, a.modifiers) = (buttons.button, held(buttons.hold));
            Request::Act(a)
        }
        Verb::Scroll { amount, at, revision, hold } => {
            let mut a = Act { action: Some(ActAction::Scroll), amount: Some(amount), revision, modifiers: held(hold), ..Act::default() };
            if !at.is_empty() {
                put(&mut a, &at)?;
            }
            Request::Act(a)
        }
        Verb::Dig { pos, face } => act(ActAction::Dig, |a| (a.pos, a.face) = (Some(pos.into()), face)),
        Verb::Goto { pos, sprint } => act(ActAction::Goto, |a| (a.pos, a.sprint) = (Some(pos.into()), sprint.then_some(true))),
        Verb::Follow { entity, ticks, sprint } => act(ActAction::Follow, |a| (a.uuid, a.ticks, a.sprint) = (Some(entity), ticks, sprint.then_some(true))),
        Verb::Command { command } => world(WorldAction::Command, |w| w.command = Some(command.join(" "))),
        Verb::Teleport { x, y, z, yaw, pitch, dimension } => world(WorldAction::Teleport, |w| {
            (w.to, w.yaw, w.pitch, w.dimension) = (Some([x, y, z]), yaw, pitch, dimension);
        }),
        Verb::Setblock { pos, block, dimension } => world(WorldAction::Setblock, |w| (w.pos, w.block, w.dimension) = (Some(pos.into()), Some(block), dimension)),
        Verb::Give { item, count } => world(WorldAction::Give, |w| (w.item, w.count) = (Some(item), count)),
        Verb::Save => world(WorldAction::Save, |_| {}),
        Verb::Stop => world(WorldAction::Stop, |_| {}),
        Verb::Wait { what: Until::Ready } => wait(WaitFor::Ready, |_| {}),
        Verb::Wait { what: Until::Screen { screen } } => wait(WaitFor::Screen, |w| w.screen = Some(screen)),
        Verb::Wait { what: Until::Block { pos, block, dimension } } => wait(WaitFor::Block, |w| (w.pos, w.block, w.dimension) = (Some(pos.into()), Some(block), dimension)),
        Verb::Wait { what: Until::Event { event, after } } => wait(WaitFor::Event, |w| (w.event, w.after) = (event, after)),
        Verb::Pause => wait(WaitFor::Pause, |_| {}),
        Verb::Step { ticks } => wait(WaitFor::Step, |w| w.ticks = Some(ticks)),
        Verb::Resume => wait(WaitFor::Resume, |_| {}),
        Verb::Tick { what: TickVerb::Rate { rate, ticks } } => wait(WaitFor::TickRate, |w| (w.rate, w.ticks) = (Some(rate), Some(ticks))),
        Verb::Shot { crop: c } => shot(ShotAction::Shot, |s| s.crop = crop(c)),
        Verb::Capture { frames, crop: c } => shot(ShotAction::Capture, |s| (s.frames, s.crop) = (Some(frames), crop(c))),
        Verb::Camera { what: Camera::Orbit { pos, distance, speed, yaw, pitch, seconds } } => shot(ShotAction::Orbit, |s| {
            (s.pos, s.distance, s.speed, s.yaw, s.pitch, s.seconds) = (Some(pos.into()), distance, speed, yaw, pitch, seconds);
        }),
        Verb::Camera { what: Camera::Pose { x, y, z, yaw, pitch, seconds } } => shot(ShotAction::Pose, |s| {
            (s.at, s.yaw, s.pitch, s.seconds) = (Some([x, y, z]), Some(yaw), Some(pitch), seconds);
        }),
        Verb::Camera { what: Camera::Reset } => shot(ShotAction::CameraReset, |_| {}),
        Verb::Hitboxes { overlay } => shot(ShotAction::Hitboxes, |s| (s.on, s.seconds) = (Some(overlay.on), overlay.seconds)),
        Verb::ChunkBorders { overlay } => shot(ShotAction::ChunkBorders, |s| (s.on, s.seconds) = (Some(overlay.on), overlay.seconds)),
        Verb::Highlight { clear: true, .. } => shot(ShotAction::ClearHighlights, |_| {}),
        Verb::Highlight { pos, entity, seconds, .. } => shot(ShotAction::Highlight, |s| (s.pos, s.uuid, s.seconds) = (pos.get(), entity, seconds)),
        Verb::Reload { what: Files::Assets { id } } => reload(ReloadAction::Assets, Some(id), None),
        Verb::Reload { what: Files::Data { id } } => reload(ReloadAction::Data, Some(id), None),
        Verb::Tweak { what: Some(TweakVerb::List), .. } => reload(ReloadAction::TweakList, None, None),
        Verb::Tweak { what: Some(TweakVerb::Reset { id }), .. } => reload(ReloadAction::TweakReset, id, None),
        Verb::Tweak { what: None, id, value } => {
            // 40 and true are values of their own. Anything else is text.
            let value = value.map(|v| serde_json::from_str(&v).ok().filter(|v: &Value| v.is_number() || v.is_boolean()).unwrap_or(json!(v)));
            reload(ReloadAction::TweakSet, id, value)
        }
        Verb::Mcp => unreachable!(),
    })
}

fn print(value: &Value) -> io::Result<()> {
    let mut out = io::stdout().lock();
    if out.is_terminal() { writeln!(out, "{value:#}") } else { writeln!(out, "{value}") }
}

/// Repeats bounded waits, so nothing in the game has to keep a subscription.
fn follow(run: &Run, after: Option<String>, limit: Option<u32>) -> Result<(), Error> {
    let send = |request: Request| link::send(run, &request, &Cancel::default()).map(|(value, _)| value);
    let emit = |page: &Value| -> io::Result<()> {
        let mut out = io::stdout().lock();
        if let Some(dropped) = page.get("dropped") {
            writeln!(out, "{}", json!({"dropped": dropped}))?;
        }
        for event in page["events"].as_array().into_iter().flatten() {
            writeln!(out, "{event}")?;
        }
        out.flush()
    };
    let mut page = send(Request::State(State { target: Some(StateTarget::Events), after, limit, ..State::default() }))?;
    loop {
        if emit(&page).is_err() {
            return Ok(());
        }
        let cursor = page["cursor"].as_str().map(String::from);
        let next = wait(WaitFor::Event, |w| (w.event, w.after, w.timeout_ms) = (Some("any".into()), cursor.clone(), Some(30_000)));
        match send(next) {
            Ok(more) => page = more,
            Err(e) if e.code == "timeout" => page = json!({"events": [], "cursor": cursor}),
            Err(e) => return Err(e),
        }
    }
}

fn execute(cli: Cli) -> Result<(), Error> {
    if let Verb::Mcp = cli.verb {
        mcp::serve();
        return Ok(());
    }
    let run = Run::find()?;
    if let Verb::Events { after, limit, follow: true } = cli.verb {
        return follow(&run, after, limit);
    }
    let mut request = to_request(cli.verb)?;
    if cli.timeout.is_some() {
        request.set_timeout(cli.timeout);
    }
    let is_shot = matches!(&request, Request::Shot(s) if s.action == Some(ShotAction::Shot));
    if is_shot && io::stdout().is_terminal() {
        return Err(usage("shot writes a PNG, so redirect it: mcdev shot > frame.png"));
    }
    let (value, images) = link::send(&run, &request, &Cancel::default())?;
    let written = match images {
        Images::One(png) => io::stdout().lock().write_all(&png),
        Images::None => print(&value),
    };
    written.map_err(|e| Error::new("write_failed", e.to_string()))
}

fn allow_negative(command: clap::Command) -> clap::Command {
    command.allow_negative_numbers(true).mut_subcommands(allow_negative)
}

fn main() -> ExitCode {
    let matches = allow_negative(Cli::command()).get_matches();
    let cli = Cli::from_arg_matches(&matches).unwrap_or_else(|e| e.exit());
    match execute(cli) {
        Ok(()) => ExitCode::SUCCESS,
        Err(error) => {
            eprintln!("{}", json!({"error": error}));
            ExitCode::FAILURE
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn parse(line: &str) -> Request {
        let matches = allow_negative(Cli::command()).try_get_matches_from(line.split(' ')).unwrap_or_else(|e| panic!("{line}: {e}"));
        to_request(Cli::from_arg_matches(&matches).unwrap().verb).unwrap_or_else(|e| panic!("{line}: {}", e.message))
    }

    #[test]
    fn verbs_become_the_requests_mcp_sends() {
        for (line, tool, args) in [
            ("mcdev state", "mc_state", json!({"target": "summary"})),
            ("mcdev state block 0 65 -2", "mc_state", json!({"target": "block", "pos": [0, 65, -2]})),
            ("mcdev state inventory", "mc_state", json!({"target": "inventory"})),
            ("mcdev state inventory 0 65 2 --side client", "mc_state", json!({"target": "inventory", "pos": [0, 65, 2], "side": "client"})),
            ("mcdev state region 0 64 0 10 74 10", "mc_state", json!({"target": "region", "pos": [0, 64, 0], "to": [10, 74, 10]})),
            ("mcdev state nbt 0 65 -2", "mc_state", json!({"target": "nbt", "pos": [0, 65, -2]})),
            ("mcdev state nbt entity abc", "mc_state", json!({"target": "nbt", "uuid": "abc"})),
            ("mcdev state components slot 3 --revision 7", "mc_state", json!({"target": "components", "slot": 3, "revision": 7})),
            ("mcdev highlight --entity abc", "mc_screenshot", json!({"action": "highlight", "uuid": "abc"})),
            ("mcdev attack", "mc_act", json!({"action": "attack"})),
            ("mcdev interact 0 65 2", "mc_act", json!({"action": "interact", "pos": [0, 65, 2]})),
            ("mcdev look -90 10", "mc_act", json!({"action": "look", "yaw": -90.0, "pitch": 10.0})),
            ("mcdev look --at -1 65 2", "mc_act", json!({"action": "look", "pos": [-1, 65, 2]})),
            ("mcdev click slot 3 --revision 7 --hold shift", "mc_act", json!({"action": "click", "slot": 3, "revision": 7, "modifiers": ["shift"]})),
            ("mcdev hover part mod:energy --revision 7", "mc_act", json!({"action": "hover", "part": "mod:energy", "revision": 7})),
            ("mcdev drag slot 3 slot 10 --revision 7", "mc_act", json!({"action": "drag", "slot": 3, "to_slot": 10, "revision": 7})),
            ("mcdev scroll -1", "mc_act", json!({"action": "scroll", "amount": -1.0})),
            ("mcdev hotbar 2", "mc_act", json!({"action": "key", "key": "key.hotbar.2"})),
            ("mcdev command time set day", "mc_world", json!({"action": "command", "command": "time set day"})),
            ("mcdev command tp @s ~ ~1 -5", "mc_world", json!({"action": "command", "command": "tp @s ~ ~1 -5"})),
            ("mcdev teleport 0.5 65 -0.5", "mc_world", json!({"action": "teleport", "to": [0.5, 65.0, -0.5]})),
            ("mcdev wait event pickup --after a:1", "mc_wait", json!({"for": "event", "event": "pickup", "after": "a:1"})),
            ("mcdev tick rate 200 --for 400", "mc_wait", json!({"for": "tick_rate", "rate": 200.0, "ticks": 400})),
            ("mcdev shot --crop 0 0 320 180", "mc_screenshot", json!({"action": "shot", "crop": [0, 0, 320, 180]})),
            ("mcdev hitboxes on", "mc_screenshot", json!({"action": "hitboxes", "on": true})),
            ("mcdev highlight --clear", "mc_screenshot", json!({"action": "clear_highlights"})),
            ("mcdev tweak example:crusher.speed 40", "mc_reload", json!({"action": "tweak_set", "id": "example:crusher.speed", "value": 40})),
        ] {
            let request = parse(line);
            assert_eq!((request.tool(), request.args()), (tool, args.clone()), "{line}");
            assert_eq!(Request::from_tool(tool, args.clone()).unwrap().args(), args, "{line}");
        }
    }

    #[test]
    fn unknown_mcp_arguments_are_refused() {
        assert!(Request::from_tool("mc_state", json!({"targt": "player"})).is_err());
    }

    #[test]
    fn durations() {
        assert_eq!(duration("5s"), Ok(5000));
        assert_eq!(duration("250ms"), Ok(250));
        assert_eq!(duration("1.5m"), Ok(90_000));
        assert!(duration("0s").is_err() && duration("2h").is_err() && duration("-1s").is_err());
    }
}
