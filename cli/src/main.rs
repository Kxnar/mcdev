//! `mcdev`: small verbs for a Minecraft started with dev.gradle. Each one sends a single request.

mod clean;
mod image;
mod lifecycle;
mod link;
mod logs;
mod mcp;
mod os;
mod request;
mod run;
mod scenario;
mod video;
mod watch;

use clap::{Args, CommandFactory, FromArgMatches, Parser, Subcommand};
use link::{Cancel, Error, Images};
use request::*;
use run::Run;
use serde::de::DeserializeOwned;
use serde_json::{Value, json};
use std::io::{self, IsTerminal, Write};
use std::path::PathBuf;
use std::process::ExitCode;

#[derive(Parser)]
#[command(name = "mcdev", version, about = "Drive the Minecraft started from this Fabric checkout.", after_help = "\
From the checkout, start a game without a window or sound and wait for it:
  mcdev start
  mcdev wait ready
To watch it, use mcdev start --window, or ./gradlew -I \"$MCDEV_HOME/dev.gradle\" runClient
In PowerShell: .\\gradlew.bat -I \"$env:MCDEV_HOME\\dev.gradle\" runClient

Then:
  mcdev setblock 0 65 2 minecraft:chest
  mcdev teleport 0.5 65 0.5
  mcdev interact 0 65 2
  mcdev wait screen minecraft:generic_9x3
  mcdev tree
  mcdev shot --out chest.png
  mcdev stop

Input says under `changed` what it did. Also worth knowing:
  mcdev batch           several commands in one call, which is much faster
  mcdev test FILE...    checks that can be repeated, as files of commands and expectations
  mcdev reload          apply whatever you edited to the running game, or mcdev watch
  mcdev wait until ...  wait for any condition a Minecraft command can test
  mcdev logs            the game's log and crash report
$MCDEV_HOME/GUIDE.md has the rest.

MCDEV_DIR, MCDEV_RUN and MCDEV_PROJECT select the run. They must match the game's.")]
pub struct Cli {
    /// How long the command may take, such as 500ms, 5s or 2m. To hold an input for a time, use --ticks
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

/// Which part of a frame to take
#[derive(Args)]
struct Picture {
    /// final (default), world without the HUD and screens, or ui alone
    #[arg(long, value_parser = name::<Stage>)]
    stage: Option<Stage>,
    /// The same as --stage world: no HUD, screens, hand or block outline
    #[arg(long, conflicts_with = "stage")]
    no_hud: bool,
    /// Framebuffer pixels
    #[arg(long, num_args = 4, value_names = ["X", "Y", "WIDTH", "HEIGHT"])]
    crop: Option<Vec<u32>>,
}

impl Picture {
    fn get(self) -> (Option<Stage>, Option<[u32; 4]>) {
        (if self.no_hud { Some(Stage::World) } else { self.stage }, self.crop.and_then(|v| v.try_into().ok()))
    }
}

#[derive(Args)]
struct Filming {
    /// File ending in .mp4 or .webm. By default a new one in the run directory
    out: Option<String>,
    /// How long to film
    #[arg(long)]
    seconds: Option<f32>,
    /// Frames per second, 60 by default
    #[arg(long)]
    fps: Option<u32>,
    /// Advance the game by exactly one frame's time per frame, however long it takes to draw
    #[arg(long)]
    fixed: bool,
    /// With --fixed: seed all randomness first, so the same scene gives the same film
    #[arg(long, requires = "fixed")]
    seed: Option<u32>,
    /// Leave the sound out. A game with a window has none to record
    #[arg(long)]
    no_sound: bool,
    #[command(flatten)]
    picture: Picture,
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
    /// left (default), right or middle
    #[arg(long, value_parser = name::<Button>)]
    button: Option<Button>,
    /// Key to hold meanwhile, such as shift. Repeatable
    #[arg(long, value_name = "KEY", value_parser = held_key)]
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
    /// Recent screen changes, block changes, pickups, damage, deaths and messages. For sounds see state sounds
    Events {
        /// Only these types: screen, block, pickup, damage, death or chat. Several are separated by commas
        event: Option<String>,
        /// Only events after this cursor
        #[arg(long)]
        after: Option<String>,
        /// The newest so many, 100 by default
        #[arg(long)]
        limit: Option<u32>,
        /// Print each new event on its own line until interrupted
        #[arg(long)]
        follow: bool,
    },
    /// Read the game's log and its newest crash report, also after it ended
    Logs {
        /// Least severe level: debug, info (default), warn or error
        #[arg(long, value_parser = name::<Level>)]
        level: Option<Level>,
        /// Only entries with this text
        #[arg(long)]
        contains: Option<String>,
        /// The newest so many, 100 by default
        #[arg(long)]
        limit: Option<u32>,
        /// Only entries after this cursor
        #[arg(long)]
        after: Option<String>,
    },
    /// List the open screen, or the tooltip under the pointer
    Tree {
        #[arg(value_parser = name::<TreeView>)]
        view: Option<TreeView>,
    },
    /// Turn the player: look YAW PITCH, look --at X Y Z, or look --entity UUID. Whole numbers aim at that block,
    /// and with a decimal point at exactly that point
    Look {
        #[arg(requires = "pitch", conflicts_with_all = ["at", "entity"])]
        yaw: Option<f32>,
        pitch: Option<f32>,
        /// A block, or an exact point with decimals
        #[arg(long, num_args = 3, value_names = ["X", "Y", "Z"])]
        at: Option<Vec<Coordinate>>,
        /// With --at and whole numbers: aim at this side of the block, such as north or up
        #[arg(long, value_parser = name::<Face>, requires = "at")]
        face: Option<Face>,
        /// An entity, by the UUID from state nearby
        #[arg(long, value_name = "UUID")]
        entity: Option<String>,
        /// Turn smoothly for this many seconds, for a film
        #[arg(long, value_name = "SECONDS")]
        over: Option<f64>,
    },
    /// Hold a movement key: forward, back, left, right, jump or sneak
    Move {
        #[arg(value_parser = name::<Direction>)]
        direction: Direction,
        /// How long to hold it, 1 by default. 20 are a second
        #[arg(long)]
        ticks: Option<u32>,
        /// Sprint meanwhile
        #[arg(long)]
        sprint: bool,
    },
    /// Press use on whatever is under the crosshair
    Use {
        /// How long to hold it, 1 by default. 20 are a second
        #[arg(long)]
        ticks: Option<u32>,
        /// Key to hold meanwhile, such as shift. Repeatable
        #[arg(long, value_name = "KEY", value_parser = held_key)]
        hold: Vec<String>,
    },
    /// Press attack, optionally aiming at a block or entity first
    Attack {
        #[command(flatten)]
        pos: MaybeBlock,
        /// An entity instead, by the UUID from state nearby
        #[arg(long, value_name = "UUID")]
        entity: Option<String>,
        /// How long to hold it, 1 by default. 20 are a second
        #[arg(long)]
        ticks: Option<u32>,
        /// Key to hold meanwhile, such as shift. Repeatable
        #[arg(long, value_name = "KEY", value_parser = held_key)]
        hold: Vec<String>,
    },
    /// Place the held block at a position, against a visible neighbour
    Place {
        #[command(flatten)]
        pos: Block,
        /// Face of the neighbour to click, such as up for the block below
        #[arg(long, value_parser = name::<Face>)]
        face: Option<Face>,
        /// Key to hold meanwhile, such as shift. Repeatable
        #[arg(long, value_name = "KEY", value_parser = held_key)]
        hold: Vec<String>,
    },
    /// Aim at a reachable block or entity and press use
    Interact {
        #[command(flatten)]
        pos: MaybeBlock,
        /// An entity instead, by the UUID from state nearby
        #[arg(long, value_name = "UUID")]
        entity: Option<String>,
        /// Side of the block to click. By default the first one that can be seen and reached
        #[arg(long, value_parser = name::<Face>)]
        face: Option<Face>,
        /// Key to hold meanwhile, such as shift. Repeatable
        #[arg(long, value_name = "KEY", value_parser = held_key)]
        hold: Vec<String>,
    },
    /// Close whatever screen is open. Does nothing if none is, where key escape would open the pause menu
    Close,
    /// Press a key such as escape, e or f3, or a mapping such as key.inventory
    Key {
        key: String,
        /// How long to hold it down, 1 by default. 20 are a second
        #[arg(long)]
        ticks: Option<u32>,
        /// Key to hold meanwhile, such as shift. Repeatable
        #[arg(long, value_name = "KEY", value_parser = held_key)]
        hold: Vec<String>,
        /// Refuse if the screen is no longer the one tree described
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
        /// Two clicks in quick succession
        #[arg(long)]
        double: bool,
    },
    /// Type text into the focused field of the open screen
    Type {
        text: String,
        /// Replace what the field holds instead of adding to it
        #[arg(long)]
        replace: bool,
        /// Refuse if the screen is no longer the one tree described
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
        /// From tree. Needed with a place to scroll at
        #[arg(long)]
        revision: Option<i64>,
        /// Key to hold meanwhile, such as shift. Repeatable
        #[arg(long, value_name = "KEY", value_parser = held_key)]
        hold: Vec<String>,
    },
    /// Mine a block with the held item
    Dig {
        #[command(flatten)]
        pos: Block,
        /// Side to mine it from
        #[arg(long, value_parser = name::<Face>)]
        face: Option<Face>,
    },
    /// Walk to a position, around obstacles
    Goto {
        #[command(flatten)]
        pos: Block,
        /// Pass this position on the way. Repeatable
        #[arg(long, num_args = 3, value_names = ["X", "Y", "Z"], action = clap::ArgAction::Append)]
        via: Vec<i32>,
        /// Sprint where it is safe
        #[arg(long)]
        sprint: bool,
    },
    /// Walk after an entity
    Follow {
        /// Its UUID, from state nearby
        entity: String,
        /// How long to follow, 200 by default. 20 are a second
        #[arg(long)]
        ticks: Option<u32>,
        /// Sprint meanwhile
        #[arg(long)]
        sprint: bool,
    },
    /// Run a Minecraft command: command "time set day". One that finds nothing to do succeeds with changed false
    Command {
        /// Also find commands that a mod registers on the client. Goes before the command
        #[arg(long)]
        client: bool,
        #[arg(required = true, trailing_var_arg = true, allow_hyphen_values = true)]
        command: Vec<String>,
    },
    /// Move the player
    Teleport {
        x: f64,
        y: f64,
        z: f64,
        /// Also turn: 0 is south, 90 west, 180 north, -90 east
        #[arg(long)]
        yaw: Option<f32>,
        /// Also look up, to -90, or down, to 90
        #[arg(long)]
        pitch: Option<f32>,
        /// Dimension ID. Defaults to the player's
        #[arg(long)]
        dimension: Option<String>,
    },
    /// Set a block: setblock 0 65 2 minecraft:chest[facing=north]
    Setblock {
        #[command(flatten)]
        pos: Block,
        block: String,
        /// Dimension ID. Defaults to the player's
        #[arg(long)]
        dimension: Option<String>,
    },
    /// Give the player an item
    Give { item: String, count: Option<u32> },
    /// Make mobs, particles and drops repeat: pause, build the scene, seed 7, step 200
    Seed { seed: u32 },
    /// Save the test world
    Save,
    /// Delete the test world, with everything in it and the player's items, and start a new one in the same game
    Reset,
    /// Start this project's client in the background, without a window or sound. Then use wait ready, which also tells
    /// at once if the launch fails
    Start {
        /// Return only when the player can act, or when the launch failed. A first build can take minutes
        #[arg(long)]
        wait: bool,
        /// Start a dedicated server instead. Minecraft's EULA must have been accepted for it
        #[arg(long)]
        server: bool,
        /// Show the window
        #[arg(long, conflicts_with = "server")]
        window: bool,
        /// Size of the picture, such as 1280x720. 854x480 by default
        #[arg(long, value_parser = |text: &str| pixels(text).map(|()| text.to_string()))]
        size: Option<String>,
        /// What a new test world is made of: flat (default) or normal
        #[arg(long, value_parser = name::<Ground>)]
        terrain: Option<Ground>,
        /// Seed for normal terrain, 0 by default
        #[arg(long)]
        seed: Option<i64>,
        /// Delete this run's test world first. Also needed to change its terrain
        #[arg(long)]
        fresh: bool,
    },
    /// Save, shut the game down and wait until it is gone. Also ends a launch that is still building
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
    #[command(visible_alias = "screenshot")]
    Shot {
        /// Write it to this file instead
        #[arg(long, short)]
        out: Option<PathBuf>,
        #[command(flatten)]
        picture: Picture,
    },
    /// Save consecutive frames as numbered PNGs and print their directory
    Capture {
        /// How many
        #[arg(long, default_value_t = 60)]
        frames: u32,
        /// Advance the game by exactly one frame's time per frame, however long it takes to draw
        #[arg(long)]
        fixed: bool,
        /// Frames per second for --fixed, 60 by default
        #[arg(long, requires = "fixed")]
        fps: Option<u32>,
        /// With --fixed: seed all randomness first, so the same scene gives the same frames
        #[arg(long, requires = "fixed")]
        seed: Option<u32>,
        #[command(flatten)]
        picture: Picture,
    },
    /// Film: record out.mp4 --seconds 5, or record start and record stop
    #[command(args_conflicts_with_subcommands = true)]
    Record {
        #[command(subcommand)]
        what: Option<Recording>,
        #[command(flatten)]
        filming: Filming,
    },
    #[command(hide = true)]
    RecordWorker { record: String },
    #[command(hide = true)]
    LaunchWorker { script: PathBuf, options: String },
    /// Put evenly spaced frames of a recording or capture directory, or several pictures, into one picture
    #[command(override_usage = "mcdev sheet [OPTIONS] <VIDEO_OR_DIRECTORY> <OUT>\n       mcdev sheet [OPTIONS] <PICTURE>... --out <OUT>")]
    Sheet {
        /// A video or directory and the picture to write, or several pictures with --out
        #[arg(required = true)]
        files: Vec<PathBuf>,
        /// The picture to write
        #[arg(long, short)]
        out: Option<PathBuf>,
        /// Columns and rows, 4x3 by default. Pictures get as many as they need
        #[arg(long, value_parser = grid)]
        tiles: Option<(u32, u32)>,
        /// Width of each frame
        #[arg(long, default_value_t = 480)]
        width: u32,
    },
    /// Compare two PNGs
    Diff {
        a: PathBuf,
        b: PathBuf,
        /// Write a picture with the changed pixels in red
        #[arg(long, short)]
        out: Option<PathBuf>,
        /// Ignore differences up to this, 0 to 255
        #[arg(long, default_value_t = 8)]
        threshold: u8,
    },
    /// Compare the next frame with snapshots/NAME.png in the project
    Snapshot {
        name: String,
        /// Keep this frame as the snapshot
        #[arg(long)]
        update: bool,
        /// Ignore differences up to this, 0 to 255
        #[arg(long, default_value_t = 8)]
        threshold: u8,
        /// Share of pixels that may differ
        #[arg(long, default_value_t = 0.001)]
        allow: f64,
        #[command(flatten)]
        picture: Picture,
    },
    /// Find out which code takes the time: trace start, then trace stop
    Trace {
        #[command(subcommand)]
        what: Tracing,
    },
    /// Run several commands with one call, each in quotes or, without any, a line each from standard input.
    ///
    /// Prints a line of JSON for each and stops at the first that fails. {revision} and other {names} stand for values
    /// of earlier results, as in test files: mcdev batch "interact 0 65 2" "wait screen minecraft:generic_9x3" tree
    /// "click slot 0 --revision {revision}"
    Batch {
        commands: Vec<String>,
        /// Continue after a command that failed
        #[arg(long)]
        keep_going: bool,
        /// Reset the test world first
        #[arg(long)]
        fresh: bool,
    },
    /// Run files of commands and expectations, described in GUIDE.md under Repeatable checks
    Test {
        /// Reset the test world before each file
        #[arg(long)]
        fresh: bool,
        #[arg(required = true)]
        files: Vec<PathBuf>,
    },
    /// Reload resources, data and Java as their files change, until interrupted
    Watch,
    /// List what mcdev left in the project: entrypoints, their classes, checks and snapshots. --apply removes it
    Clean {
        /// Remove what is listed, after copying it to a backup outside the project
        #[arg(long)]
        apply: bool,
        /// Also this project's test worlds, logs and recordings in the mcdev directory. These get no backup
        #[arg(long)]
        runs: bool,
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
        /// An entity instead, by the UUID from state nearby
        #[arg(long)]
        entity: Option<String>,
        /// Remove every outline
        #[arg(long, conflicts_with_all = ["pos", "entity"])]
        clear: bool,
        /// How long, 60 by default
        #[arg(long)]
        seconds: Option<f32>,
    },
    /// Apply edited Java, resources and data to the running game. Without a subcommand, whatever was edited
    Reload {
        #[command(subcommand)]
        what: Option<Files>,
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
    /// Position, health, held item, game mode and more
    Player,
    /// The block at a position, with its state
    Block(Block),
    /// The player's inventory, or a container's
    Inventory {
        #[command(flatten)]
        pos: MaybeBlock,
    },
    /// One entity, by the UUID from nearby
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
    /// Entities around the player or a position, also as state entities
    #[command(visible_alias = "entities")]
    Nearby {
        /// In blocks, 8 by default
        radius: Option<f64>,
        /// Only this entity type, such as minecraft:pig
        #[arg(long = "type")]
        entity_type: Option<String>,
        /// Around this position instead of the player
        #[arg(long, num_args = 3, value_names = ["X", "Y", "Z"])]
        at: Option<Vec<i32>>,
        /// 100 by default
        #[arg(long)]
        limit: Option<u32>,
    },
    /// Block entity data: nbt X Y Z, or nbt entity UUID
    Nbt { at: Vec<String> },
    /// Item components: components hand, or components slot N --revision R
    Components {
        at: Vec<String>,
        /// From tree. Needed with a slot
        #[arg(long)]
        revision: Option<i64>,
    },
    /// Entries of a registry, or one of them
    Registry {
        registry: String,
        id: Option<String>,
        /// Only entries of this mod
        #[arg(long)]
        namespace: Option<String>,
        /// At most this many, 1000 by default
        #[arg(long)]
        limit: Option<u32>,
    },
    /// What a tag contains: tag block minecraft:logs
    Tag {
        registry: String,
        id: String,
        /// At most this many, 1000 by default
        #[arg(long)]
        limit: Option<u32>,
    },
    /// One recipe
    Recipe { id: String },
    /// The client pack that supplies a file such as example:textures/block/lamp.png
    Resource { id: String },
    /// What is playing and what played recently, also in a silent game
    Sounds {
        /// Only this one, such as minecraft:block.chest.open
        id: Option<String>,
        /// Only sounds after this cursor
        #[arg(long)]
        after: Option<String>,
        /// At most this many, 20 by default
        #[arg(long)]
        limit: Option<u32>,
    },
    /// Frame, CPU and GPU times and tick times
    Performance,
}

#[derive(Subcommand)]
enum Until {
    /// The world is loaded and, on a client, the player can act
    Ready,
    /// A menu type, exact title or class from tree, or none
    Screen { screen: String },
    /// This many game ticks, 20 a second. Also in a paused world, which then stays paused
    Ticks { ticks: u32 },
    /// Until a command succeeds: wait until "if block 0 65 2 example:lamp[lit=true]" --ticks 100
    Until {
        /// Tried every tick. One that starts with if or unless goes to /execute
        #[arg(required = true, num_args = 1..)]
        command: Vec<String>,
        /// Wait until its result is this number or in this range, such as 5.. or 1..3
        #[arg(long)]
        result: Option<String>,
        /// Fail with not_met after this many ticks. Without it, only at the timeout
        #[arg(long)]
        ticks: Option<u32>,
        /// Ticks per second meanwhile, up to 10000, to wait faster than real time
        #[arg(long)]
        rate: Option<f32>,
    },
    /// A block at a position, optionally in a state: wait block 0 65 2 minecraft:furnace[lit=true]
    Block {
        #[command(flatten)]
        pos: Block,
        block: String,
        /// Dimension ID. Defaults to the player's
        #[arg(long)]
        dimension: Option<String>,
    },
    /// This many more frames. Returns how long they took
    Frames { frames: u32 },
    /// The next event: screen, block, pickup, damage, death, chat or any. Several are separated by commas
    Event {
        event: Option<String>,
        /// Events kept since this cursor count too
        #[arg(long)]
        after: Option<String>,
    },
    /// A sound the player can hear, such as minecraft:block.chest.open, or any
    Sound {
        sound: Option<String>,
        /// Sounds kept since this cursor count too
        #[arg(long)]
        after: Option<String>,
    },
}

#[derive(Subcommand)]
enum TickVerb {
    /// Run --for ticks at up to this many per second
    Rate {
        rate: f32,
        /// How many ticks to run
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
        /// In blocks, 5 by default
        #[arg(long)]
        distance: Option<f32>,
        /// Degrees per second
        #[arg(long)]
        speed: Option<f32>,
        /// Where to begin
        #[arg(long)]
        yaw: Option<f32>,
        /// Angle from above, 25 by default
        #[arg(long)]
        pitch: Option<f32>,
        /// How long, 60 by default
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
        /// How long to stay, 60 by default
        #[arg(long)]
        seconds: Option<f32>,
        /// Move there smoothly for this many seconds, from the last pose or the player's eyes
        #[arg(long, value_name = "SECONDS")]
        over: Option<f32>,
    },
    /// Return to the player
    Reset,
}

#[derive(Args)]
struct Overlay {
    #[arg(value_parser = on_off, action = clap::ArgAction::Set)]
    on: bool,
    /// How long, 60 by default
    #[arg(long)]
    seconds: Option<f32>,
}

#[derive(Subcommand)]
enum Recording {
    /// Start filming and return
    Start(Filming),
    /// End the recording and return its file
    Stop,
}

#[derive(Subcommand)]
enum Tracing {
    /// Begin measuring
    Start,
    /// Write a trace for Perfetto and list the most expensive sections
    Stop {
        /// Sections to list
        #[arg(long)]
        limit: Option<u32>,
    },
}

#[derive(Subcommand)]
enum Files {
    /// Every edited Java source, mixins included. With JetBrains' Java any change, else method bodies
    Java,
    /// Client files, such as example:textures/block/lamp.png. Several take one reload. Without any, all edited ones
    Assets {
        ids: Vec<String>,
        /// Directory name in resourcepacks/, if the file is there and elsewhere too
        #[arg(long)]
        pack: Option<String>,
    },
    /// Server files, such as example:recipe/lamp.json. Several take one reload. Without any, all edited ones
    Data {
        ids: Vec<String>,
        /// Directory name in resourcepacks/, if the file is there and elsewhere too
        #[arg(long)]
        pack: Option<String>,
    },
}

#[derive(Subcommand)]
enum TweakVerb {
    /// Every value with its range
    List,
    /// Put one value back, or all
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

fn grid(text: &str) -> Result<(u32, u32), String> {
    let size = text.split_once('x').and_then(|(c, r)| Some((c.parse().ok()?, r.parse().ok()?)));
    size.filter(|(c, r)| (1..=20).contains(c) && (1..=20).contains(r)).ok_or_else(|| "expected columns and rows such as 4x3".into())
}

/// `1280x720`, within what a window can be.
pub fn pixels(text: &str) -> Result<(), String> {
    let size: Option<(u32, u32)> = text.split_once('x').and_then(|(w, h)| Some((w.parse().ok()?, h.parse().ok()?)));
    let fits = size.is_some_and(|(w, h)| (320..=7680).contains(&w) && (240..=4320).contains(&h));
    if fits { Ok(()) } else { Err("expected a size between 320x240 and 7680x4320, such as 1280x720".into()) }
}

/// Seconds after --hold look right, but it takes a key.
fn held_key(text: &str) -> Result<String, String> {
    if text.starts_with(|c: char| c.is_ascii_digit()) && duration(text).is_ok() {
        return Err("--hold names a key to hold meanwhile, such as shift. How long is --ticks, 20 a second".into());
    }
    Ok(text.into())
}

fn duration(text: &str) -> Result<u64, String> {
    let split = text.find(|c: char| c.is_ascii_alphabetic()).unwrap_or(text.len());
    let scale = match &text[split..] {
        "ms" => 1.0,
        "s" | "" => 1000.0,
        "m" => 60_000.0,
        _ => return Err("expected a time such as 500ms, 5s or 2m".into()),
    };
    match text[..split].parse::<f64>() {
        Ok(n) if n > 0.0 && n * scale <= 3_600_000.0 => Ok((n * scale).ceil() as u64),
        _ => Err("expected a time between 1ms and 60m, such as 500ms, 5s or 2m".into()),
    }
}

/// One number of `look --at`. A decimal point asks for the point itself instead of the block there.
#[derive(Clone, Copy, Debug)]
struct Coordinate {
    value: f64,
    exact: bool,
}

impl std::str::FromStr for Coordinate {
    type Err = String;

    fn from_str(text: &str) -> Result<Self, String> {
        let exact = text.contains('.');
        // Whole numbers are blocks, which have a limited range.
        let value = if exact { text.parse().ok().filter(|n: &f64| n.is_finite()) } else { text.parse::<i32>().ok().map(f64::from) };
        value.map(|value| Coordinate { value, exact }).ok_or_else(|| "expected a number".into())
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
    Request::Reload(Reload { action: Some(action), id, value, ..Reload::default() })
}

fn record(action: RecordAction, filming: Filming) -> Request {
    let (stage, crop) = filming.picture.get();
    let fixed = filming.fixed.then_some(true);
    Request::Record(Record { action: Some(action), out: filming.out, seconds: filming.seconds, fps: filming.fps, stage, crop, fixed, seed: filming.seed, sound: filming.no_sound.then_some(false), timeout_ms: None })
}

fn state(what: Option<What>, side: Option<Side>, dimension: Option<String>) -> Result<Request, Error> {
    let mut s = State { side, dimension, ..State::default() };
    s.target = Some(match what {
        None => StateTarget::Summary,
        Some(What::Player) => StateTarget::Player,
        Some(What::Target) => StateTarget::Target,
        Some(What::Performance) => StateTarget::Performance,
        Some(What::Sounds { id, after, limit }) => {
            (s.id, s.after, s.limit) = (id, after, limit);
            StateTarget::Sounds
        }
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
        Some(What::Nearby { radius, entity_type, at, limit }) => {
            (s.radius, s.entity_type, s.limit) = (radius, entity_type, limit);
            s.pos = at.and_then(|p| p.try_into().ok());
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
        Verb::Events { event, after, limit, .. } => Request::State(State { target: Some(StateTarget::Events), event, after, limit, ..State::default() }),
        Verb::Logs { level, contains, limit, after } => Request::State(State { target: Some(StateTarget::Logs), level, contains, limit, after, ..State::default() }),
        Verb::Tree { view } => Request::Tree(Tree { view, timeout_ms: None }),
        Verb::Look { yaw, pitch, at, face, entity, over } => act(ActAction::Look, |a| {
            (a.yaw, a.pitch, a.face, a.uuid, a.over) = (yaw, pitch, face, entity, over);
            let at = at.unwrap_or_default();
            if at.iter().any(|c| c.exact) {
                a.at = at.iter().map(|c| c.value).collect::<Vec<_>>().try_into().ok();
            } else {
                a.pos = at.iter().map(|c| c.value as i32).collect::<Vec<_>>().try_into().ok();
            }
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
        Verb::Close => act(ActAction::Close, |_| {}),
        Verb::Hotbar { slot } => act(ActAction::Key, |a| a.key = Some(format!("key.hotbar.{slot}"))),
        Verb::Click { at, buttons, double } => {
            let mut a = Act { action: Some(ActAction::Click), revision: Some(at.revision), ..Act::default() };
            put(&mut a, &at.at)?;
            (a.button, a.modifiers, a.double) = (buttons.button, held(buttons.hold), double.then_some(true));
            Request::Act(a)
        }
        Verb::Type { text, replace, revision } => act(ActAction::Type, |a| (a.text, a.replace, a.revision) = (Some(text), replace.then_some(true), revision)),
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
        Verb::Goto { pos, via, sprint } => act(ActAction::Goto, |a| {
            (a.pos, a.sprint) = (Some(pos.into()), sprint.then_some(true));
            a.via = (!via.is_empty()).then(|| via.chunks_exact(3).map(|p| [p[0], p[1], p[2]]).collect());
        }),
        Verb::Follow { entity, ticks, sprint } => act(ActAction::Follow, |a| (a.uuid, a.ticks, a.sprint) = (Some(entity), ticks, sprint.then_some(true))),
        Verb::Command { client, command } => world(WorldAction::Command, |w| (w.command, w.side) = (Some(command.join(" ")), client.then_some(Side::Client))),
        Verb::Teleport { x, y, z, yaw, pitch, dimension } => world(WorldAction::Teleport, |w| {
            (w.to, w.yaw, w.pitch, w.dimension) = (Some([x, y, z]), yaw, pitch, dimension);
        }),
        Verb::Setblock { pos, block, dimension } => world(WorldAction::Setblock, |w| (w.pos, w.block, w.dimension) = (Some(pos.into()), Some(block), dimension)),
        Verb::Give { item, count } => world(WorldAction::Give, |w| (w.item, w.count) = (Some(item), count)),
        Verb::Seed { seed } => world(WorldAction::Seed, |w| w.seed = Some(seed)),
        Verb::Save => world(WorldAction::Save, |_| {}),
        Verb::Reset => world(WorldAction::Reset, |_| {}),
        Verb::Stop => world(WorldAction::Stop, |_| {}),
        Verb::Wait { what: Until::Ready } => wait(WaitFor::Ready, |_| {}),
        Verb::Wait { what: Until::Ticks { ticks } } => wait(WaitFor::Ticks, |w| w.ticks = Some(ticks)),
        Verb::Wait { what: Until::Until { command, result, ticks, rate } } => wait(WaitFor::Until, |w| {
            (w.command, w.result, w.ticks, w.rate) = (Some(command.join(" ")), result, ticks, rate);
        }),
        Verb::Wait { what: Until::Screen { screen } } => wait(WaitFor::Screen, |w| w.screen = Some(screen)),
        Verb::Wait { what: Until::Block { pos, block, dimension } } => wait(WaitFor::Block, |w| (w.pos, w.block, w.dimension) = (Some(pos.into()), Some(block), dimension)),
        Verb::Wait { what: Until::Frames { frames } } => wait(WaitFor::Frames, |w| w.frames = Some(frames)),
        Verb::Wait { what: Until::Event { event, after } } => wait(WaitFor::Event, |w| (w.event, w.after) = (event, after)),
        Verb::Wait { what: Until::Sound { sound, after } } => wait(WaitFor::Sound, |w| (w.sound, w.after) = (sound, after)),
        Verb::Pause => wait(WaitFor::Pause, |_| {}),
        Verb::Step { ticks } => wait(WaitFor::Step, |w| w.ticks = Some(ticks)),
        Verb::Resume => wait(WaitFor::Resume, |_| {}),
        Verb::Tick { what: TickVerb::Rate { rate, ticks } } => wait(WaitFor::TickRate, |w| (w.rate, w.ticks) = (Some(rate), Some(ticks))),
        Verb::Shot { picture, .. } | Verb::Snapshot { picture, .. } => shot(ShotAction::Shot, |s| (s.stage, s.crop) = picture.get()),
        Verb::Capture { frames, fixed, fps, seed, picture } => shot(ShotAction::Capture, |s| {
            (s.frames, s.fps, s.fixed, s.seed) = (Some(frames), fps, fixed.then_some(true), seed);
            (s.stage, s.crop) = picture.get();
        }),
        Verb::Record { what: Some(Recording::Start(filming)), .. } => record(RecordAction::Start, filming),
        Verb::Record { what: Some(Recording::Stop), .. } => Request::Record(Record { action: Some(RecordAction::Stop), ..Record::default() }),
        Verb::Record { what: None, filming } => record(RecordAction::Record, filming),
        Verb::Trace { what: Tracing::Start } => Request::Trace(Trace { action: Some(TraceAction::Start), ..Trace::default() }),
        Verb::Trace { what: Tracing::Stop { limit } } => Request::Trace(Trace { action: Some(TraceAction::Stop), limit, timeout_ms: None }),
        Verb::Camera { what: Camera::Orbit { pos, distance, speed, yaw, pitch, seconds } } => shot(ShotAction::Orbit, |s| {
            (s.pos, s.distance, s.speed, s.yaw, s.pitch, s.seconds) = (Some(pos.into()), distance, speed, yaw, pitch, seconds);
        }),
        Verb::Camera { what: Camera::Pose { x, y, z, yaw, pitch, seconds, over } } => shot(ShotAction::Pose, |s| {
            (s.at, s.yaw, s.pitch, s.seconds, s.over) = (Some([x, y, z]), Some(yaw), Some(pitch), seconds, over);
        }),
        Verb::Camera { what: Camera::Reset } => shot(ShotAction::CameraReset, |_| {}),
        Verb::Hitboxes { overlay } => shot(ShotAction::Hitboxes, |s| (s.on, s.seconds) = (Some(overlay.on), overlay.seconds)),
        Verb::ChunkBorders { overlay } => shot(ShotAction::ChunkBorders, |s| (s.on, s.seconds) = (Some(overlay.on), overlay.seconds)),
        Verb::Highlight { clear: true, .. } => shot(ShotAction::ClearHighlights, |_| {}),
        Verb::Highlight { pos, entity, seconds, .. } => shot(ShotAction::Highlight, |s| (s.pos, s.uuid, s.seconds) = (pos.get(), entity, seconds)),
        Verb::Reload { what: None } => reload(ReloadAction::Changed, None, None),
        Verb::Reload { what: Some(Files::Java) } => reload(ReloadAction::Java, None, None),
        Verb::Reload { what: Some(Files::Assets { ids, pack }) } => Request::Reload(Reload::files(ReloadAction::Assets, ids, pack)),
        Verb::Reload { what: Some(Files::Data { ids, pack }) } => Request::Reload(Reload::files(ReloadAction::Data, ids, pack)),
        Verb::Tweak { what: Some(TweakVerb::List), .. } => reload(ReloadAction::TweakList, None, None),
        Verb::Tweak { what: Some(TweakVerb::Reset { id }), .. } => reload(ReloadAction::TweakReset, id, None),
        Verb::Tweak { what: None, id, value } => {
            // 40 and true are values of their own. Anything else is text.
            let value = value.map(|v| serde_json::from_str(&v).ok().filter(|v: &Value| v.is_number() || v.is_boolean()).unwrap_or(json!(v)));
            reload(ReloadAction::TweakSet, id, value)
        }
        Verb::Mcp | Verb::RecordWorker { .. } | Verb::LaunchWorker { .. } | Verb::Sheet { .. } | Verb::Diff { .. } | Verb::Test { .. } | Verb::Batch { .. } | Verb::Start { .. } | Verb::Watch | Verb::Clean { .. } => return Err(usage("this command sends no request")),
    })
}

fn print(value: &Value) -> io::Result<()> {
    let mut out = io::stdout().lock();
    if out.is_terminal() { writeln!(out, "{value:#}") } else { writeln!(out, "{value}") }
}

/// Repeats bounded waits, so nothing in the game has to keep a subscription.
fn follow(run: &Run, event: Option<String>, after: Option<String>, limit: Option<u32>) -> Result<(), Error> {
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
    let mut page = send(Request::State(State { target: Some(StateTarget::Events), event: event.clone(), after, limit, ..State::default() }))?;
    loop {
        if emit(&page).is_err() {
            return Ok(());
        }
        let cursor = page["cursor"].as_str().map(String::from);
        let next = wait(WaitFor::Event, |w| (w.event, w.after, w.timeout_ms) = (event.clone().or(Some("any".into())), cursor.clone(), Some(30_000)));
        match send(next) {
            Ok(more) => page = more,
            Err(e) if e.code == "timeout" => page = json!({"events": [], "cursor": cursor}),
            Err(e) => return Err(e),
        }
    }
}

/// What a command leaves to print.
pub enum Output {
    Json(Value),
    Png(Vec<u8>),
    None,
}

/// Answers a request, from the game or from what it left on disk.
pub fn dispatch(run: &Run, request: &Request, cancel: &Cancel) -> Result<(Value, Images), Error> {
    match request {
        Request::State(state) if state.target == Some(StateTarget::Logs) => logs::read(run, state).map(|log| (log, Images::None)),
        Request::Record(record) => video::record(run, record).map(|result| (result, Images::None)),
        Request::Reload(all) if all.action == Some(ReloadAction::Changed) => reload_changed(run, all, cancel).map(|result| (result, Images::None)),
        _ if request.is_wait_ready() => lifecycle::wait_ready(run, request, cancel).map(|result| (result, Images::None)),
        _ if request.is_stop() => lifecycle::stop(run, request, cancel).map(|result| (result, Images::None)),
        _ => link::send(run, request, cancel),
    }
    .map_err(|error| logs::explain(run, error))
}

/// Java first, because new code may expect the new files but old code never does.
fn reload_changed(run: &Run, all: &Reload, cancel: &Cancel) -> Result<Value, Error> {
    let mut out = json!({});
    for (key, action) in [("java", ReloadAction::Java), ("data", ReloadAction::Data), ("assets", ReloadAction::Assets)] {
        match link::send(run, &Request::Reload(Reload { action: Some(action), ..all.clone() }), cancel) {
            Ok((result, _)) => out[key] = result,
            Err(mut error) => {
                error.message = format!("{key}: {}", error.message);
                if out != json!({}) {
                    error.detail.get_or_insert(json!({}))["done"] = out;
                }
                return Err(error);
            }
        }
    }
    Ok(out)
}

impl Cli {
    /// The same command as a step of a file or batch, where some make no sense.
    pub fn within(self) -> Result<Cli, Error> {
        match self.verb {
            Verb::Mcp | Verb::Watch | Verb::Batch { .. } | Verb::Clean { .. } | Verb::RecordWorker { .. } | Verb::LaunchWorker { .. } | Verb::Events { follow: true, .. } => Err(usage("this command only works by itself")),
            _ => Ok(self),
        }
    }
}

pub fn run_verb(run: &Run, cli: Cli, cancel: &Cancel) -> Result<Output, Error> {
    let unwritten = |e: io::Error| Error::new("write_failed", e.to_string());
    let show = |line: &Value| print(line);
    match &cli.verb {
        Verb::RecordWorker { record } => return video::work(run, record).map(|()| Output::None),
        Verb::LaunchWorker { script, options } => return lifecycle::work(run, script, options).map(|()| Output::None),
        Verb::Sheet { files, out, tiles, width } => return video::sheet(files, out.as_deref(), *tiles, *width).map(Output::Json),
        Verb::Diff { a, b, out, threshold } => return image::diff(a, b, out.as_deref(), *threshold).map(Output::Json),
        Verb::Watch => return watch::watch(run, show).map(|()| Output::None),
        Verb::Test { files, fresh } => {
            let mut results = vec![];
            let failures = scenario::test(run, files, *fresh, cancel, |result| results.push(result.clone()))?;
            if failures > 0 {
                return Err(Error { code: "tests_failed".into(), message: format!("{failures} of {} files failed", files.len()), detail: Some(json!({"files": results})) });
            }
            return Ok(Output::Json(json!({"files": results})));
        }
        Verb::Start { wait: until_ready, server, window, size, terrain, seed, fresh } => {
            let options = lifecycle::Options { detached: true, window: *window, server: *server, size: size.clone(), terrain: *terrain, seed: *seed, fresh: *fresh };
            let mut started = lifecycle::start(run, &options)?;
            if *until_ready {
                let request = wait(WaitFor::Ready, |w| w.timeout_ms = cli.timeout.or(Some(600_000)));
                started["ready"] = dispatch(run, &request, cancel)?.0;
                started["state"] = json!("ready");
            }
            return Ok(Output::Json(started));
        }
        _ => {}
    }
    let file = if let Verb::Shot { out, .. } = &cli.verb { out.clone() } else { None };
    let snapshot = if let Verb::Snapshot { name, update, threshold, allow, .. } = &cli.verb { Some((name.clone(), *update, *threshold, *allow)) } else { None };
    let mut request = to_request(cli.verb)?;
    if cli.timeout.is_some() {
        request.set_timeout(cli.timeout);
    }
    let (value, images) = dispatch(run, &request, cancel)?;
    match (images, file, snapshot) {
        (Images::One(png), _, Some((name, update, threshold, allow))) => image::snapshot(&run.root, &run.dir, &name, &png, update, threshold, allow).map(Output::Json),
        (Images::One(png), Some(file), _) => {
            std::fs::write(&file, png).map_err(unwritten)?;
            let mut value = value;
            value["file"] = json!(file);
            Ok(Output::Json(value))
        }
        (Images::One(png), None, None) => Ok(Output::Png(png)),
        (Images::None, ..) => Ok(Output::Json(value)),
    }
}

fn execute(cli: Cli) -> Result<(), Error> {
    if let Verb::Mcp = cli.verb {
        mcp::serve();
        return Ok(());
    }
    let run = Run::find()?;
    if let Verb::Events { event, after, limit, follow: true } = cli.verb {
        return follow(&run, event, after, limit);
    }
    let unwritten = |e: io::Error| Error::new("write_failed", e.to_string());
    // These print each result as soon as it is there.
    if let Verb::Test { files, fresh } = &cli.verb {
        let failures = scenario::test(&run, files, *fresh, &Cancel::default(), |result| drop(print(result)))?;
        return if failures == 0 { Ok(()) } else { Err(Error::new("tests_failed", format!("{failures} of {} files failed", files.len()))) };
    }
    if let Verb::Batch { commands, keep_going, fresh } = cli.verb {
        let commands = if commands.is_empty() { io::stdin().lines().collect::<Result<_, _>>().map_err(unwritten)? } else { commands };
        let failures = scenario::batch(&run, &commands, fresh, keep_going, &Cancel::default(), |step| drop(print(&step)))?;
        return if failures == 0 { Ok(()) } else { Err(Error::new("batch_failed", format!("{failures} of {} commands failed", commands.len()))) };
    }
    if let Verb::Clean { apply, runs } = cli.verb {
        let result = clean::clean(&run, apply, runs)?;
        return print(&result).map_err(|e| Error::new("write_failed", e.to_string()));
    }
    if matches!(cli.verb, Verb::Shot { out: None, .. }) && io::stdout().is_terminal() {
        return Err(usage("shot writes a PNG, so redirect it or name a file: mcdev shot --out frame.png"));
    }
    match run_verb(&run, cli, &Cancel::default())? {
        Output::Png(png) => io::stdout().lock().write_all(&png),
        Output::Json(value) => print(&value),
        Output::None => Ok(()),
    }
    .map_err(|e| Error::new("write_failed", e.to_string()))
}

/// Reads the words of one command, without the program's name.
pub fn parse(words: &[String]) -> Result<Cli, Error> {
    let words = std::iter::once("mcdev").chain(words.iter().map(String::as_str));
    allow_negative(Cli::command()).try_get_matches_from(words).and_then(|m| Cli::from_arg_matches(&m)).map_err(|e| misused(&e))
}

fn allow_negative(command: clap::Command) -> clap::Command {
    command.allow_negative_numbers(true).mut_subcommands(allow_negative)
}

/// clap's own words, without its headings.
fn misused(error: &clap::Error) -> Error {
    let text = error.render().to_string();
    let text = text.split("\n\nFor more information").next().unwrap_or(&text);
    usage(text.trim().trim_start_matches("error: "))
}

fn main() -> ExitCode {
    use clap::error::ErrorKind::{DisplayHelp, DisplayHelpOnMissingArgumentOrSubcommand, DisplayVersion};
    os::prepare();
    let parsed = allow_negative(Cli::command()).try_get_matches().and_then(|m| Cli::from_arg_matches(&m));
    let cli = match parsed {
        Ok(cli) => cli,
        // Programs get an error like any other. People get clap's.
        Err(e) if !io::stderr().is_terminal() && ![DisplayHelp, DisplayHelpOnMissingArgumentOrSubcommand, DisplayVersion].contains(&e.kind()) => {
            eprintln!("{}", json!({"error": misused(&e)}));
            return ExitCode::from(2);
        }
        Err(e) => e.exit(),
    };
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
            ("mcdev look --at -1 66.6 2", "mc_act", json!({"action": "look", "at": [-1.0, 66.6, 2.0]})),
            ("mcdev look --at 1.0 65.0 2.0", "mc_act", json!({"action": "look", "at": [1.0, 65.0, 2.0]})),
            ("mcdev look 90 0 --over 1.5", "mc_act", json!({"action": "look", "yaw": 90.0, "pitch": 0.0, "over": 1.5})),
            ("mcdev close", "mc_act", json!({"action": "close"})),
            ("mcdev type hello --replace", "mc_act", json!({"action": "type", "text": "hello", "replace": true})),
            ("mcdev command --client example toggle", "mc_world", json!({"action": "command", "command": "example toggle", "side": "client"})),
            ("mcdev reset", "mc_world", json!({"action": "reset"})),
            ("mcdev wait ticks 40", "mc_wait", json!({"for": "ticks", "ticks": 40})),
            ("mcdev wait until if block 0 65 -2 minecraft:stone --ticks 100", "mc_wait", json!({"for": "until", "command": "if block 0 65 -2 minecraft:stone", "ticks": 100})),
            ("mcdev wait until data get entity @s Pos[1] --result ..5 --rate 200", "mc_wait", json!({"for": "until", "command": "data get entity @s Pos[1]", "result": "..5", "rate": 200.0})),
            ("mcdev events chat,death --limit 3", "mc_state", json!({"target": "events", "event": "chat,death", "limit": 3})),
            ("mcdev state entities 20 --type minecraft:pig --at 0 65 -2", "mc_state", json!({"target": "nearby", "radius": 20.0, "type": "minecraft:pig", "pos": [0, 65, -2]})),
            ("mcdev camera pose 0 70 -5 0 20 --over 3", "mc_screenshot", json!({"action": "pose", "at": [0.0, 70.0, -5.0], "yaw": 0.0, "pitch": 20.0, "over": 3.0})),
            ("mcdev reload assets", "mc_reload", json!({"action": "assets"})),
            ("mcdev reload", "mc_reload", json!({"action": "changed"})),
            ("mcdev click slot 3 --revision 7 --hold shift", "mc_act", json!({"action": "click", "slot": 3, "revision": 7, "modifiers": ["shift"]})),
            ("mcdev hover part mod:energy --revision 7", "mc_act", json!({"action": "hover", "part": "mod:energy", "revision": 7})),
            ("mcdev drag slot 3 slot 10 --revision 7", "mc_act", json!({"action": "drag", "slot": 3, "to_slot": 10, "revision": 7})),
            ("mcdev scroll -1", "mc_act", json!({"action": "scroll", "amount": -1.0})),
            ("mcdev hotbar 2", "mc_act", json!({"action": "key", "key": "key.hotbar.2"})),
            ("mcdev command time set day", "mc_world", json!({"action": "command", "command": "time set day"})),
            ("mcdev command tp @s ~ ~1 -5", "mc_world", json!({"action": "command", "command": "tp @s ~ ~1 -5"})),
            ("mcdev teleport 0.5 65 -0.5", "mc_world", json!({"action": "teleport", "to": [0.5, 65.0, -0.5]})),
            ("mcdev wait event pickup --after a:1", "mc_wait", json!({"for": "event", "event": "pickup", "after": "a:1"})),
            ("mcdev state sounds a:b --limit 5", "mc_state", json!({"target": "sounds", "id": "a:b", "limit": 5})),
            ("mcdev wait sound a:b --after a:1", "mc_wait", json!({"for": "sound", "sound": "a:b", "after": "a:1"})),
            ("mcdev tick rate 200 --for 400", "mc_wait", json!({"for": "tick_rate", "rate": 200.0, "ticks": 400})),
            ("mcdev wait frames 200", "mc_wait", json!({"for": "frames", "frames": 200})),
            ("mcdev goto 5 65 -5 --via 1 65 1 --via 2 65 -2 --sprint", "mc_act", json!({"action": "goto", "pos": [5, 65, -5], "via": [[1, 65, 1], [2, 65, -2]], "sprint": true})),
            ("mcdev logs --level warn --limit 5", "mc_state", json!({"target": "logs", "level": "warn", "limit": 5})),
            ("mcdev trace stop --limit 3", "mc_trace", json!({"action": "stop", "limit": 3})),
            ("mcdev shot --no-hud", "mc_screenshot", json!({"action": "shot", "stage": "world"})),
            ("mcdev capture --frames 9 --fixed --fps 30", "mc_screenshot", json!({"action": "capture", "frames": 9, "fixed": true, "fps": 30})),
            ("mcdev capture --fixed --seed 7", "mc_screenshot", json!({"action": "capture", "frames": 60, "fixed": true, "seed": 7})),
            ("mcdev seed 7", "mc_world", json!({"action": "seed", "seed": 7})),
            ("mcdev record out.mp4 --seconds 2 --fps 30", "mc_record", json!({"action": "record", "out": "out.mp4", "seconds": 2.0, "fps": 30})),
            ("mcdev record start --stage ui", "mc_record", json!({"action": "start", "stage": "ui"})),
            ("mcdev record --seconds 1 --no-sound", "mc_record", json!({"action": "record", "seconds": 1.0, "sound": false})),
            ("mcdev record stop", "mc_record", json!({"action": "stop"})),
            ("mcdev reload java", "mc_reload", json!({"action": "java"})),
            ("mcdev reload assets a:b.png", "mc_reload", json!({"action": "assets", "id": "a:b.png"})),
            ("mcdev reload assets a:b.png a:c.png --pack extra", "mc_reload", json!({"action": "assets", "ids": ["a:b.png", "a:c.png"], "pack": "extra"})),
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
    fn the_game_knows_recordings_as_captures() {
        assert_eq!(parse("mcdev record out.mp4 --seconds 2").wire(), ("mc_screenshot", json!({"action": "record", "seconds": 2.0})));
        assert_eq!(parse("mcdev record stop").wire(), ("mc_screenshot", json!({"action": "record_stop"})));
    }

    #[test]
    fn names_agents_guess_are_understood() {
        let args = |tool, args: Value| Request::from_tool(tool, args).unwrap().args();
        assert_eq!(args("mc_act", json!({"action": "attack", "entity": "abc", "hold": ["shift"]})), json!({"action": "attack", "uuid": "abc", "modifiers": ["shift"]}));
        assert_eq!(args("mc_state", json!({"target": "entities"})), json!({"target": "nearby"}));
        assert_eq!(Request::from_tool("mc_screenshot", json!({"out": "a.png"})).unwrap().wire().1, json!({}));
    }

    #[test]
    fn mistakes_say_what_to_do() {
        let error = |line: &str| match super::parse(&line.split(' ').map(String::from).collect::<Vec<_>>()) {
            Err(e) => (e.code, e.message),
            Ok(_) => panic!("{line}"),
        };
        for (line, text) in [("key e --hold 1500ms", "--ticks"), ("key e --timeout soon", "500ms, 5s or 2m"), ("shot --siz 3", "--siz"), ("start --size big", "1280x720")] {
            let (code, message) = error(line);
            assert!(code == "bad_request" && message.contains(text) && !message.starts_with("error"), "{message}");
        }
    }

    /// Agents only know an option from its help.
    #[test]
    fn everything_has_help() {
        fn walk(command: &clap::Command, path: &str, bare: &mut Vec<String>) {
            for arg in command.get_arguments().filter(|a| a.get_long().is_some() && a.get_help().is_none()) {
                bare.push(format!("{path} --{}", arg.get_long().unwrap()));
            }
            for sub in command.get_subcommands().filter(|c| !c.is_hide_set()) {
                let path = format!("{path} {}", sub.get_name());
                if sub.get_about().is_none() {
                    bare.push(path.clone());
                }
                walk(sub, &path, bare);
            }
        }
        let mut bare = vec![];
        walk(&Cli::command(), "mcdev", &mut bare);
        assert!(bare.is_empty(), "{bare:#?}");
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
