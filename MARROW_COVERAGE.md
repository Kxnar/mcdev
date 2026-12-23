# Archived Marrow source audit

[Implementation plan](IMPLEMENTATION_PLAN.md) · [Pinned Marrow source](https://github.com/MarrowMC/marrow/tree/de3ad576be7559d49bb050ff9f54d3a6dbcfe8fd) · 23 December 2026

**Historical research only.** The [current plan](IMPLEMENTATION_PLAN.md) supersedes all proposed Fabric work below. The tables document what we found at the pinned revision. The decision, owner and explanation columns preserve the earlier comparison for reference. None of those assignments define current features, future work or release requirements.

“Plan” and “Adapt” refer to ideas considered in the old draft. “Exclude” records where the old draft had no counterpart. The checker is an independent research utility. Neither the game nor the CLI uses it.

## Evidence and scope

The checker finds **1,052 scoped identifiers in a pinned tree of 1,361 files**. The main entry points include 41 registered CLI commands, seven MCP tools, 16 method/route pairs and 40 action spellings. Runtime and library checks include all 32 E2E kinds, 45 hook bits, 136 v2 service opcodes and 84 workspace members.

[CLI](#cli-decisions) · [Control](#agent-operations) · [Tests](#tests-and-media) · [SDK](#sdk-and-host-boundary) · [Packages](#package-audit) · [Secondary operations](#secondary-operations-and-observability)

The inventory below reconciles the command registry and dispatcher, drive verbs and shorthand, MCP tool declarations, HTTP dispatch and action strings, wait predicates, bot jobs, events, E2E and recording kinds, SDK services and opcodes, simulation helpers, wire commands, queries, hooks, and every workspace member. Supporting non-workspace surfaces follow at the end. A declaration, a handler, a queued job and a confirmed game effect are distinct. Do not sum these overlapping counts as product features.

Recheck with `python3 audit_marrow.py /path/to/marrow` on a clean unpacked [source archive](https://codeload.github.com/MarrowMC/marrow/tar.gz/de3ad576be7559d49bb050ff9f54d3a6dbcfe8fd), using its top-level directory. The fingerprint includes every file except Git metadata. Local build products or edits deliberately fail the check. The checker only reads files. It uses targeted source patterns and records the first matching location per family and key. These are audited surfaces, not an automatic discovery system for arbitrary future features. It compares exact names, route methods, duplicate matrix keys, the source fingerprint and historical IDs. Run it again on an upstream update, inspect every source change and update the pin, inventory and decisions together. It cannot establish functional equivalence. The audit unit is a capability. Flags, payload fields, individual game recipes and private helper functions are considered under their parent operation. Site editorial pages, generated assets and third-party code are not additional product operations.

### Important distinctions

- [The MCP server](https://github.com/MarrowMC/marrow/blob/de3ad576be7559d49bb050ff9f54d3a6dbcfe8fd/cli/cmd_drive_mcp_dev_install.blood#L3098) declares seven tools. Recording, trace control, events and configuration are additional HTTP functionality. Our local socket and grouped tools do not promise Marrow protocol compatibility.
- [The goto handler](https://github.com/MarrowMC/marrow/blob/de3ad576be7559d49bb050ff9f54d3a6dbcfe8fd/packages/agent/agent/bot_media.blood#L556) queues destinations or waypoints. [The bot library](https://github.com/MarrowMC/marrow/blob/de3ad576be7559d49bb050ff9f54d3a6dbcfe8fd/packages/agent/bot/nav.blood) contains voxel A* and replanning. This does not prove automatic routing in every live call. Follow is an internal job. The external coding agent can chain observed player actions in a scenario. Marrow's mob goals do not imply an autonomous crafting planner.
- [Marrow's status](https://github.com/MarrowMC/marrow/blob/de3ad576be7559d49bb050ff9f54d3a6dbcfe8fd/README.md) marks all 29 upstream image comparisons and end-to-end reload latency pending. The 315 ms figure is compilation only. The [tier runner](https://github.com/MarrowMC/marrow/blob/de3ad576be7559d49bb050ff9f54d3a6dbcfe8fd/tests/e2e/README.md) permits pending results in some modes. Our required checks cannot pass when evidence is missing.
- The runtime loader has a three-trap, 60-second rolling window. The agent tracker also defines a separate 60-frame constant. Neither gives Fabric the ability to unload arbitrary Java code. The [runtime](https://github.com/MarrowMC/marrow/blob/de3ad576be7559d49bb050ff9f54d3a6dbcfe8fd/packages/runtime/lib.blood#L3362) can stage a serialized slot replacement. Our fallback is a known-good worker plus replay. Both systems need restarts for registry changes.

## CLI decisions

[Registration and dispatch](https://github.com/MarrowMC/marrow/blob/de3ad576be7559d49bb050ff9f54d3a6dbcfe8fd/cli/main.blood#L74). The checker can print the implementation file and line for each entry with `--locations`. Names in the second column are exact source keys separated by spaces. Help and version switches are listed separately.

| Family | Source keys | Old decision | Old ID | Earlier proposal or reason |
|---|---|---|---|---|
| CLI | new | Adapt | M7 | Scaffold a standard Gradle project with minimal, UI, world or rendering examples. No Blood template. Build the chosen fixture. |
| CLI | check | Adapt | P1 | Validate dependency cycles, sides, missing resources and Mixin wiring. Report offending symbol or file. No Blood rules. |
| CLI | test | Plan | T1 | Run declared JVM and Fabric suites when the native test adapter qualifies. Match executed IDs and counts. |
| CLI | prop | Adapt | M6 | Replay a failing generated case by seed, then reduce it. Replace internal pack checks with public mod invariants. |
| CLI | abi-gen | Adapt | M1b | Check shared schema and JVM/Rust vectors for drift. Native vtables and generated Blood ABI stay out. |
| CLI | build-host | Exclude | — | Fabric already supplies the game host. Build the probe and agent as development dependencies. |
| CLI | build | Plan | M1a M2 | Invoke the real wrapper. Distinguish staged development classes and final artifact by digest. |
| CLI | fuse | Exclude | — | AOT compilation, bytecode patch tables and native pack fusion would change the shipped mod format. |
| CLI | inspect | Adapt | P1 | Inspect metadata, nested artifacts, dependencies, contents and hashes of normal JARs. No native pack reader. |
| CLI | mvmap | Adapt | M7 | Show and verify exact-version symbol translations against resolved class descriptors, including unmapped names. |
| CLI | import-assets | Adapt | P1 | Use `audit assets --dry-run` for supplied resources, metadata, policies and notice provenance. No binary pack compilation or automatic asset copying. |
| CLI | dev | Plan | W1 | Watch edits continuously and return one confirmed result per settled generation. |
| CLI | install | Exclude | — | No Prism patch, account or personal instance management. Use a development-only integration. |
| CLI | drive | Adapt | M1b M3a M4 M3b A1a A1b T2 | Drive owned workers or explicitly opted-in developer sessions through the typed registry. Observe by default on attach. |
| CLI | mcp | Adapt | M1b M3a M4 | Discover the grouped tools, invoke a check and retrieve artifacts over stdio. Connect only through owner-verified rendezvous. |
| CLI | skill | Plan | M1b M5 | Print a host-neutral, version-matched agent guide with commands generated from the registry. |
| CLI | bench | Adapt | B2 | Synthetic graph, tick, startup and lookup profiles. Native fuse and mmap microbenchmarks have no Fabric counterpart. |
| CLI | bench-ab | Adapt | B1 B2 | Compare selected builds on disposable identical worlds with per-host paired measurements. |
| CLI | bench-all | Adapt | B2 | Compose workload, baseline, audit and report phases. Merge explicitly supplied host results, with absent hardware unmeasured. |
| CLI | audit-legacy audit-mods | Adapt | P1 | Static single/multiple directory JAR audit and ranked cost indicators. No implicit launcher discovery. |
| CLI | diff-png | Plan | M4 | Offline dimensions, crop, threshold, image metrics and optional difference image on supplied pairs. |
| CLI | parity | Plan | P2 | Evaluate a named set of control/candidate capture pairs. Missing input cannot pass. |
| CLI | mod-parity | Adapt | P2 | Compare released and development mods, registry contents, behavior and pixels without native image parsing. |
| CLI | snapshot | Plan | M4 | Compare a golden directory and update only by explicit review. |
| CLI | sdk | Adapt | M7 | Inspect location and version of resolved Fabric dependencies and optional adapter SDK. Gradle resolves the SDK. |
| CLI | docs | Plan | D1 | Extract API documentation by symbol, check examples, report file and line. |
| CLI | arena-init | Plan | M2 | Create an owned reproducible flat world, seed and camera/options manifest. Reuse closed templates only. |
| CLI | launch-plan | Adapt | P1 | Dry-run resolved Loom classpath, natives, JDK, audio, flags and working paths with credentials removed. |
| CLI | capture-docs capture-site | Adapt | D1 | Select and regenerate manifest-keyed guide and showcase media locally. No site deployment. |
| CLI | encode-web | Adapt | C1 | Encode stills, recorded frames and optional audio for WebP/WebM. Native MVID format excluded. |
| CLI | gen-pack gen-200-mods | Adapt | B2 | Deterministic dependency and heterogeneous workload generators with a 200-mod preset. Use Fabric artifacts. |
| CLI | extract-baselines | Adapt | B2 | Import existing compatible receipts or labelled external observations without scanning private profiles. |
| CLI | e2e | Plan | M2 | Validate, filter and run scenarios, bind all assertions to observed results. See the E2E rows below. |
| CLI | record | Adapt | C1 | Scripted video, sweeps and contact sheets. Keep replayable inputs separate from video. |
| CLI | mc-driver | Adapt | M7 | Matrix of approved game/JDK tuples through Loom. No vanilla agent injection or legacy launcher. |
| CLI | test-tiers | Adapt | M5 | Select L0–L3, dry-run prerequisites, filter and report required versus optional tests. Our tiers describe evidence, not Marrow's exact task layout. |
| CLI | doctor | Plan | M1a | Verify build and game prerequisites, then worker health when available. |
| CLI | tree | Plan | P1 | Return resolved order, missing dependencies, cycles, duplicates and nested ownership. |
| Global | help --help -h version --version -V | Plan | M1a | Report command help, schema, toolkit version and matched components. |

## Agent operations

[Driver](https://github.com/MarrowMC/marrow/blob/de3ad576be7559d49bb050ff9f54d3a6dbcfe8fd/cli/cmd_drive_mcp_dev_install.blood#L357) · [HTTP router](https://github.com/MarrowMC/marrow/blob/de3ad576be7559d49bb050ff9f54d3a6dbcfe8fd/packages/agent/agent/lib.blood#L3875) · [bot and media](https://github.com/MarrowMC/marrow/blob/de3ad576be7559d49bb050ff9f54d3a6dbcfe8fd/packages/agent/agent/bot_media.blood) · [jobs](https://github.com/MarrowMC/marrow/blob/de3ad576be7559d49bb050ff9f54d3a6dbcfe8fd/packages/agent/bot/jobs.blood). Route keys include the method. Aliases count as distinct input spellings, not distinct outcomes.

| Family | Source keys | Old decision | Old ID | Earlier proposal or reason |
|---|---|---|---|---|
| MCP | mc_state | Plan | M3a | mc_state.inspect with actor, side and observation revision. |
| MCP | mc_tree | Plan | M4 | mc_ui returns keyed widgets and geometry, including adapter-defined nodes. |
| MCP | mc_act | Adapt | M3a M4 M3b A1a A1b | mc_act, mc_build and mc_session split input, code changes and lifecycle by permission. |
| MCP | mc_wait | Plan | M3a M4 | mc_wait tracks a condition or an explicit clock domain. |
| MCP | mc_bench | Adapt | T2 | mc_bench samples frame and tick costs. Label sampled versus measured attribution. |
| MCP | mc_logs | Plan | M1b | mc_debug.logs with severity, source and cursor. |
| MCP | mc_screenshot | Plan | M4 | mc_capture gets an in-process PNG or crop without stealing focus. |
| Drive | state wait bench logs | Plan | M1b M3a T2 | Query state, barriers, counters and paged diagnostics. |
| Drive | tree shot screenshot act cmd look goto place interact | Adapt | M4 A1a A1b | Same intent via role-checked operations, no HTTP requirement. |
| Shorthand | click key cmd look goto place interact slider toggle reload | Adapt | M4 A1a A1b M3b | Resolve shortcuts into typed requests. Reload goes through the safe planner. |
| HTTP | GET/state GET/tree GET/bench GET/logs GET/screenshot | Adapt | M1b M3a M4 T2 | Core queries above, including screenshot region, log watermark and frame spikes. |
| HTTP | POST/act | Adapt | M3a M3b M4 M6 A1a A1b W1 | Authenticated actions including reload, profile changes and settings under the appropriate lease. |
| HTTP | POST/wait | Adapt | M3a M4 A1a A1b | Clock and predicate barriers per available domain with observation receipts. |
| HTTP | GET/events | Plan | A1a A1b | Ordered bot and custom world events with loss reporting. |
| HTTP | POST/record/start POST/record/stop GET/record/status | Plan | C1 | Start/stop, progress, frame counts and encoder outcome. |
| HTTP | POST/trace/start POST/trace/stop GET/trace/last GET/trace/export | Plan | T2 | Bounded recording, most recent trace and explicit Perfetto-compatible export. |
| HTTP | POST/config | Adapt | W1 | Typed supported configuration updates with readback. Unrecognised settings restart or block. |
| Act | key click mouse_move slider text toggle click_slot select_hotbar type_text type | Plan | M4 | Virtual press, release and tap, keyed or coordinate click, cursor, editable fields and container actions. |
| Act | pack knob set_pack set_knob | Adapt | W1 M4 | Select installed test packs and supported settings through adapters. No custom shader compiler. |
| Act | cmd clock quit | Adapt | M3a M4 A1a | Restricted fixture commands, wall/step selection and owned shutdown. |
| Act | mod_reload mod_toggle | Adapt | M3b M6 | Redefine eligible code, otherwise restart. Change optional mods through dependency-checked profiles and relaunch. |
| Act | look place interact use_item | Plan | M4 A1b | M4 virtual input with reach and observed effects. A1b composes longer jobs. |
| Act | move goto stop dig | Plan | A1b | Movement, navigation, cancellation and physical mining with effect checks. |
| Act | attack | Adapt | A1a A1b | Coordinates drive a physical attack. Entity-ID direct damage is privileged setup only. |
| Act | teleport give | Adapt | M4 A1a | M4 bounded fixture setup. A1a adds headless operations. |
| Act | spawn_entity fill_blocks set_time set_weather | Adapt | A1a | Privileged setup on disposable worlds only. |
| Act | load_schematic | Adapt | A1a M7 | Upstream sends place template. Vanilla structures first. File conversions are separate library operations below. |
| Act | load_chunk unload_chunk | Adapt | A1a | Request load or remove a force ticket. Verify actual residency independently. |
| Act | save_world reload_world | Adapt | M2 M3a A1a | Upstream save-all and reload commands. Data reload does not prove save reopening. Use M2 restart for persistence. |
| Act | chat | Adapt | A1a A1b | Synthetic local actors on isolated test servers only. |
| Wait | Frames TreeHas StateEq Idle SplashDone JobDone | Plan | M3a M4 A1a A1b | Frame budget, selector, scalar predicate, drained actions, ready state and terminal receipt. Idle alone proves no effect. |
| Clock | Wall Step | Plan | M3a M4 C1 | Server stepping, client observation and optional exact client stepping in C1. |
| Events | JOB_DONE CHAT DAMAGE DEATH BLOCK SCREEN PICKUP STUCK | Plan | A1a A1b | Preserve ordered events plus adapter events. Distinguish event from action acknowledgment. |
| Job | Idle Move Look Goto Dig Place Interact UseItem Attack Follow | Adapt | A1b | Support point and moving-target jobs, report idle explicitly. Follow is internal upstream. |
| JobState | Queued Running Succeeded Failed Cancelled TimedOut | Plan | A1b | FIFO per actor with bounded history and stable terminal reasons. |
| WorldAction | Teleport Give SpawnEntity FillBlocks LoadSchematic LoadChunk UnloadChunk SaveWorld ReloadWorld SetTime SetWeather Chat ClickSlot SelectHotbar TypeText AttackEntity | Adapt | M2 M3a M4 M7 A1a A1b | Separate privileged setup, virtual input and direct damage by entity ID. |
| AgentAction | Key Click ClickPos MouseMove Slider Text Toggle Pack Knob Cmd Clock ModReload ModToggle Quit | Adapt | M3a M4 M3b M6 W1 A1a | Resolve UI and session actions with the restrictions above. |

## Tests and media

[E2E kinds](https://github.com/MarrowMC/marrow/blob/de3ad576be7559d49bb050ff9f54d3a6dbcfe8fd/cli/cmd_e2e.blood#L92) · [recording timeline](https://github.com/MarrowMC/marrow/blob/de3ad576be7559d49bb050ff9f54d3a6dbcfe8fd/cli/cmd_record.blood) · [parity cases](https://github.com/MarrowMC/marrow/blob/de3ad576be7559d49bb050ff9f54d3a6dbcfe8fd/tests/e2e/parity_cases.json). A failed capability check cannot stand in for an executed assertion.

| Family | Source keys | Old decision | Old ID | Earlier proposal or reason |
|---|---|---|---|---|
| E2E | State Act Config Wait Tree Screenshot Bench Logs Events | Adapt | M1b M3a M4 W1 T2 A1a A1b | Invoke shared operations through the scenario runner. Match observed state and transport authorization separately. |
| E2E | StateEq TreeHas BlockState InventoryCheck PlayerNear | Plan | M2 M4 A1b | Assert properties, position radius, keyed UI role, visibility, bounds, stacks and absence. |
| E2E | DiffPng PixelBoundsNonzero ScreenshotOk RegionPixelDelta | Plan | M4 P2 | Assert decoded dimensions, nonblank alpha/luma, expected change or stability in selected regions. |
| E2E | LogsAbsent HttpStatus RingCounters ProcessExit | Adapt | M1b M2 A1a C1 | Check forbidden diagnostics, error/denial codes, dropped or corrupt records and timed exit. Local protocol replaces HTTP status. |
| E2E | MetaIdPreserved EntityRoundtrip MsavExists PersistenceEq FluidRoundtrip | Adapt | M2 M6 | Compare canonical components, damage, enchants, entity state, actual save files and fluid units before/after. No Marrow save format. |
| E2E | ConduitState CapbankCluster MultiblockFormed MultiblockUnformed PatternEncoded | Adapt | M6 | Adapter assertions for network membership, storage merge/split, structures, drops and recipes. Unsupported mods return blocked. |
| Record | WaitReady Act Config Capture Sleep Cmd CameraSweep Orbit | Adapt | C1 | Replay readiness, input, config, local commands, media holds and deterministic camera keyframes. Sleep is a wall-time effect only. |
| Easing | EaseInOut Linear | Plan | C1 | Check first, middle and last sampled poses. |
| Sweep | Look Teleport | Adapt | C1 | Camera motion or explicit fixture teleport. Never score cinematic transport as player travel. |
| PaceMode | Realtime FixedStep | Plan | C1 | Distinguish dropped wall-time frames from incomplete fixed-step timelines. |
| RecordCodec | Mp4H264 WebmVp9 PngSeq | Plan | C1 | Capability-check encoder availability and verify playable output or numbered frames. |
| RecordCodec | MvidRle | Exclude | — | Marrow-specific frame container. Lossless PNG sequences serve interchange. |
| RecordState | Idle Recording Draining | Plan | C1 | Do not mark complete until queued frames and encoder drain. |
| Stage | FINAL WORLD UI | Adapt | C1 | Final framebuffer first. Separate world and UI only on verified render adapters. |

## SDK and host boundary

[Legacy API](https://github.com/MarrowMC/marrow/blob/de3ad576be7559d49bb050ff9f54d3a6dbcfe8fd/packages/sdk/lib.blood#L667) · [v2 services](https://github.com/MarrowMC/marrow/blob/de3ad576be7559d49bb050ff9f54d3a6dbcfe8fd/packages/sdk/services_v2.blood#L383) · [opcodes](https://github.com/MarrowMC/marrow/blob/de3ad576be7559d49bb050ff9f54d3a6dbcfe8fd/packages/sdk/vtable_proxy.blood) · [simulation](https://github.com/MarrowMC/marrow/blob/de3ad576be7559d49bb050ff9f54d3a6dbcfe8fd/packages/sdk/sim_host.blood). Keys omit the raw identifier escape. The goal is to test the effects of these services. Fabric and the user's code remain responsible for implementing the game features. No SDK binary compatibility is proposed.

| Family | Source keys | Old decision | Old ID | Earlier proposal or reason |
|---|---|---|---|---|
| Core | tick dt wall_time_ns mc_code host_caps_mask log mod_meta rng_seed cfg_get_str event_context gui_screen_open gui_screen_id camera_pose command_text combat_info send_chat | Adapt | M3a M4 A1a A1b W1 | Observe clocks, capabilities, config, camera, UI, combat and local actor actions, preserving side and origin. |
| Core | state_handle_get state_handle_set cancel_event set_clipboard suppress_vanilla_drops | Exclude | — | No runtime state pointers, global gameplay veto or desktop clipboard. Verify effects via adapters, local text buffers and drops. |
| Input | key_down mouse_pos mouse_buttons scroll_delta typed_chars mods_mask key_just_pressed key_just_released | Plan | M4 | Press, release, text, pointer and scroll through a virtual client input device. |
| Assets | read_asset localize asset_exists | Plan | P1 | Resolve effective resource and localization including origin. |
| Net | send_server send_player send_tracking recv | Adapt | M6 | Observe and test declared payload paths in a local cohort. No new networking API for mods. |
| Admin | exec_cmd set_weather set_time broadcast | Adapt | A1a | Typed local setup with phase and scope checks. |
| UiV2 | viewport tokens measure_text line_height surface glyph_run item region sprite nine_slice tiled_sprite text_edit sense sense_ex hit_test slot slot_ex hovered_ingredient exclusions drag_payload set_drag_payload drag_slots drag_axis push_clip pop_clip push_layer pop_layer begin_tooltip tooltip scroll_offset set_scroll_offset capture_mouse set_focus | Adapt | M4 M7 | Inspect and exercise geometry, hover, tooltip, drag, focus, clipping and layer effects. Preview assets. No replacement UI renderer. |
| GpuV2 | set_camera set_fov | Plan | C1 | Reproducible capture pose and field of view. |
| GpuV2 | mesh_register mesh_draw_instanced bones_upload particles_draw tex_destroy line_draw beam_draw mesh_upload_v32 mesh_unregister texture_upload_rgba8 mesh_set_texture terrain_region_submit terrain_host_pass texture_delete | Exclude | — | GPU resource lifetime and terrain dispatch belong to the renderer. Test visible effects and opt-in recording sinks. |
| WorldRead | get_block is_loaded raycast light_at sees_sky biome_at redstone_get entity_query_box player_list player_slot_get port_slot_get player_pos player_dim port_query_neighbor player_selected_slot | Adapt | M3a A1a A1b M6 | Query actual world, players, line of sight and exposed ports with typed unsupported fields. |
| WorldWrite | set_block fill_box spawn_entity apply_damage play_sound set_player_slot set_carried drop_item storage_transfer mark_section_dirty open_screen port_insert port_extract port_transfer player_effect port_sync_state close_screen chunk_force | Adapt | A1a M4 M6 | Setup, interact, check sound events, client sync, transfers and ticket cleanup. Port semantics require an adapter. |
| WorldWrite | port_register port_unregister set_damage_out component_intern | Exclude | — | Leave service registration, event rewriting and object interning with mods. Assert resulting damage and components. |
| Save | save_blob load_blob mark_dirty cfg_get cfg_set | Adapt | M2 W1 | Persist, reload and inspect typed observations. Do not read opaque private bytes by assumption. |
| DataV2 | tag_has recipe_count find_def_id canonical_hash | Plan | P1 P2 M3a | Compare IDs, effective tags, recipes and normalized data hashes. |
| DataV2 | read_clot_section | Exclude | — | No native binary section format in Fabric. |
| Host | mc_version frame dt time_ns world_time pos angles dim key tapped key_mods chars pointer mouse_down scroll cursor cmd send_to send_all send_tracking send_server recv asset cfg set_cfg log mod_count mod_info mod_id mod_toggle mod_reload | Adapt | M1b M3a M3b M4 M6 W1 A1a P1 | Legacy aggregate of core/input/network services above. Toggle via disposable profile restart. |
| Ui | panel tab button slider toggle text input plot surface glyph_run item region push_layer pop_layer push_clip pop_clip sense slot hovered_ingredient begin_tooltip | Adapt | M4 | Drive and inspect widgets, not a widget toolkit. |
| Gpu | viewport set_fov set_camera | Adapt | C1 M4 | Observe framebuffer and control the test camera. |
| Gpu | tex_create tex_upload mesh_register mesh_draw_instanced line_draw mark_chunk_dirty register_material_hint | Exclude | — | Leave graphics resource management to the renderer. |
| World | seed get_block set_block fill_box raycast redstone_get redstone_set chunk_force biome_at light_at sees_sky rain thunder time01 emit_column emit_ore storage_transfer storage_list player_list player_pose player_dim player_uuid player_inv_get player_inv_transfer player_cursor player_xp player_add_xp player_teleport player_set_move player_damage player_effect open_screen close_screen entity_spawn entity_despawn entity_query_box item_drop save_blob load_blob play_sound spawn_particle | Adapt | M2 A1a A1b M4 M6 P2 | Seeded real-world fixtures, setup, observations and round trips. Test worldgen outputs in new chunks instead of implementing an ore generator. |
| Data | block_count find_block item_count find_item find_fluid find_chemical find_entity tag_has recipe_count localize | Adapt | P1 P2 M3a M6 | Registry and resource queries where defined. Chemical types require adapters. |
| Data | read_bin_subtable | Exclude | — | Native pack subtables have no Fabric counterpart. |
| Sim | pack_block_pos pack_chunk_pos DimWorld.new SimPlayer.new SimState.new sim_new sim_close sim_set_key sim_tap_key sim_push_char sim_click sim_set_slider sim_set_hovered sim_set_slot_action sim_push_packet sim_add_player sim_add_storage_port sim_set_content_pack sim_add_tag sim_advance_frame | Adapt | M6 | JVM fakes for time, input, sparse world, UI, ports and messages. Calibrate to real game results. No universal zero-JVM simulator. |
| Sim | SimPortBus.new SimPortBus.len SimPortBus.register_full SimPortBus.sync_state SimPortBus.register SimPortBus.unregister SimPortBus.get SimPortBus.query_neighbor SimPortBus.insert SimPortBus.extract SimPortBus.transfer SimPortBus.unregister_mod | Adapt | M6 | Model side, ownership, capacity and simulated versus committed transfers. Check conservation. |
| Sim | sim_set_clot_section | Exclude | — | Native section injection has no target format. |

### Native operations

[Wire declarations](https://github.com/MarrowMC/marrow/blob/de3ad576be7559d49bb050ff9f54d3a6dbcfe8fd/packages/core/wire/lib.blood) · [additional wire definitions](https://github.com/MarrowMC/marrow/blob/de3ad576be7559d49bb050ff9f54d3a6dbcfe8fd/packages/core/wire/abi_schema.blood). Prefixes OP_, HOOK_, CMD_, QUERY_ and BMOD_OP_ are implicit. Command excludes the WRAP ring sentinel. Opcode groups inherit the semantic decisions above. The native calling convention itself is excluded.

| Family | Source keys | Old decision | Old ID | Earlier proposal or reason |
|---|---|---|---|---|
| Hook | INIT SHUTDOWN CLIENT_TICK SERVER_TICK FRAME_BEGIN WORLD_POST HUD_2D FRAME_END INPUT RESIZE PLAYER_JOIN PLAYER_LEAVE NET_C2S NET_S2C CHUNK_LOAD CHUNK_UNLOAD WORLD_LOAD WORLD_SAVE CONFIG_RELOAD COMMAND_EXEC | Adapt | M3a M4 M6 | Adapter observations, barriers, render captures and packet timing, with capabilities per version. |
| Hook | REGISTER_CONTENT BLOCK_PLACE BLOCK_BREAK BLOCK_INTERACT PORTAL_IGNITE ENTITY_TICK COMBAT_DAMAGE ITEM_ACTION EFFECT_TICK LOOT_MODIFY | Adapt | A1a A1b P2 | Test resulting registrations, actions, transitions and drops. No generic hook takeover. |
| Hook | CHUNK_GEN CHUNK_NOISE CHUNK_SURFACE CHUNK_CARVE CHUNK_DECORATE | Adapt | P2 | Compare fresh generated regions and block distributions at fixed seeds. No terrain synthesis pipeline. |
| Hook | WORLD_SHADOW WORLD_GBUFFER WORLD_DEFERRED WORLD_TRANSLUCENT WORLD_RENDER_INSTANCED VESSEL_TERRAIN_REBUILD VESSEL_TERRAIN_DRAW VESSEL_ENTITY_CULL VESSEL_HUD_CACHE VESSEL_STATE_DEDUP | Exclude | — | Renderer-specific pass injection and optimisations are outside development tooling. |
| Alias | TERRAIN_REBUILD TERRAIN_DRAW ENTITY_CULL HUD_CACHE STATE_DEDUP | Exclude | — | Alternative names for bits 40–44, no extra hooks. |
| Command | SET_BLOCK CHAT SOUND TELEPORT EXEC CURSOR BLOCK_BATCH INVENTORY_DELTA DROP_ITEMS OPEN_SCREEN PARTICLE_BATCH ENTITY_SPAWN ENTITY_DESPAWN ENTITY_SYNC APPLY_DAMAGE EFFECT_SYNC STACK_MUTATE GRANT_ADVANCEMENT ADD_STAT STORAGE_TRANSFER SELECT_HOTBAR SET_PLAYER_SLOT SET_CARRIED CONSUME_HELD DROP_ITEM SPAWN_WORLD_ITEM SYNTH_MOUSE CHUNK_FORCE PLAY_SOUND_OGG | Adapt | A1a A1b M4 M6 | Fixture effects, real interaction, captured sound/particle observations and player state. Preserve setup provenance. |
| Command | NET_SEND DIRTY_CHUNK BAKE_ICON MARK_SECTION_DIRTY WORLD_MIRROR_SYNC COMPONENT_INTERN PORT_MIRROR_SYNC | Adapt | M6 M7 | Observe normal game sync, item renders and state updates. Do not replicate the wire. |
| Command | CLIPBOARD | Exclude | — | Keep text internal to the test client. |
| Query | BOOT_US LAST_ERROR MOD_LIST_JSON ASSET_BYTES UI_TREE_JSON ASSET_LIST MODEL_QUADS COLUMN_HEIGHT CMD_TREE ABI_SCHEMA_HASH SHADER_STATE SHADER_PACK_META | Adapt | P1 M3a M4 C1 | Metrics, metadata, commands, rendered models, height and supported shader settings. No arbitrary raw graphics buffers. |
| Query | CLASS_PATCH CLOT_SECTION BIN_SUBTABLE SHADER_STAGE_FBOS SHADER_BLOCK_ENTITY_LUT | Exclude | — | Native patch, pack and shader internals are absent. |
| Module | ABI_VER INIT SHUTDOWN DISPATCH SERIALIZE DESERIALIZE HOOKS_MASK EXPORT_VTBL | Exclude | — | Native module ABI excluded. Use protocol negotiation and optional versioned state replay instead. |
| Opcode | CORE_TICK CORE_DT CORE_WALL_TIME_NS CORE_MC_CODE CORE_HOST_CAPS_MASK CORE_LOG CORE_MOD_META CORE_RNG_SEED CORE_CFG_GET_STR CORE_EVENT_CONTEXT CORE_GUI_SCREEN_OPEN CORE_GUI_SCREEN_ID CORE_CAMERA_POSE CORE_COMMAND_TEXT CORE_COMBAT_INFO CORE_SEND_CHAT | Adapt | M3a M4 A1a A1b W1 | Core service decision above applies. No native ABI. |
| Opcode | CORE_STATE_HANDLE_GET CORE_STATE_HANDLE_SET CORE_CANCEL_EVENT CORE_SET_CLIPBOARD CORE_SUPPRESS_VANILLA_DROPS | Exclude | — | Core service decision above applies. No native ABI. |
| Opcode | INPUT_KEY_DOWN INPUT_MOUSE_POS INPUT_MOUSE_BUTTONS INPUT_SCROLL_DELTA INPUT_TYPED_CHARS INPUT_MODS_MASK INPUT_KEY_JUST_PRESSED INPUT_KEY_JUST_RELEASED | Plan | M4 | Input service decision above applies. No native ABI. |
| Opcode | ASSETS_READ_ASSET ASSETS_LOCALIZE ASSETS_ASSET_EXISTS | Plan | P1 | Assets service decision above applies. No native ABI. |
| Opcode | NET_SEND_SERVER NET_SEND_PLAYER NET_SEND_TRACKING NET_RECV | Adapt | M6 | Net service decision above applies. No native ABI. |
| Opcode | ADMIN_EXEC_CMD ADMIN_SET_WEATHER ADMIN_SET_TIME ADMIN_BROADCAST | Adapt | A1a | Admin service decision above applies. No native ABI. |
| Opcode | UI_VIEWPORT UI_TOKENS UI_MEASURE_TEXT UI_LINE_HEIGHT UI_SURFACE UI_GLYPH_RUN UI_ITEM UI_REGION UI_SPRITE UI_NINE_SLICE UI_TILED_SPRITE UI_TEXT_EDIT UI_SENSE UI_SENSE_EX UI_HIT_TEST UI_SLOT UI_SLOT_EX UI_HOVERED_INGREDIENT UI_EXCLUSIONS UI_DRAG_PAYLOAD UI_SET_DRAG_PAYLOAD UI_DRAG_SLOTS UI_DRAG_AXIS UI_PUSH_CLIP UI_POP_CLIP UI_PUSH_LAYER UI_POP_LAYER UI_BEGIN_TOOLTIP UI_TOOLTIP UI_SCROLL_OFFSET UI_SET_SCROLL_OFFSET UI_CAPTURE_MOUSE UI_SET_FOCUS | Adapt | M4 M7 | UiV2 service decision above applies. No native ABI. |
| Opcode | GPU_MESH_REGISTER GPU_MESH_DRAW_INSTANCED GPU_BONES_UPLOAD GPU_PARTICLES_DRAW GPU_TEX_DESTROY GPU_LINE_DRAW GPU_BEAM_DRAW GPU_MESH_UPLOAD_V32 GPU_MESH_UNREGISTER GPU_TERRAIN_REGION_SUBMIT GPU_TERRAIN_HOST_PASS GPU_TEX_DELETE GPU_TEX_UPLOAD_RGBA8 GPU_MESH_BIND_TEX | Exclude | — | GpuV2 service decision above applies. No native ABI. |
| Opcode | GPU_SET_CAMERA GPU_SET_FOV | Plan | C1 | GpuV2 service decision above applies. No native ABI. |
| Opcode | WR_GET_BLOCK WR_IS_LOADED WR_RAYCAST WR_LIGHT_AT WR_SEES_SKY WR_BIOME_AT WR_REDSTONE_GET WR_ENTITY_QUERY_BOX WR_PLAYER_LIST WR_PLAYER_SLOT_GET WR_PORT_SLOT_GET WR_PLAYER_POS WR_PLAYER_DIM WR_PORT_QUERY_NEIGHBOR WR_PLAYER_SELECTED_SLOT | Adapt | M3a A1a A1b M6 | WorldRead service decision above applies. No native ABI. |
| Opcode | WW_SET_BLOCK WW_FILL_BOX WW_SPAWN_ENTITY WW_APPLY_DAMAGE WW_PLAY_SOUND WW_SET_PLAYER_SLOT WW_SET_CARRIED WW_DROP_ITEM WW_STORAGE_TRANSFER WW_MARK_SECTION_DIRTY WW_OPEN_SCREEN WW_PORT_INSERT WW_PORT_EXTRACT WW_PORT_TRANSFER WW_PLAYER_EFFECT WW_PORT_SYNC_STATE WW_CLOSE_SCREEN WW_CHUNK_FORCE | Adapt | A1a M4 M6 | WorldWrite service decision above applies. No native ABI. |
| Opcode | WW_PORT_REGISTER WW_PORT_UNREGISTER WW_COMPONENT_INTERN WW_SET_DAMAGE_OUT | Exclude | — | WorldWrite service decision above applies. No native ABI. |
| Opcode | SAVE_SAVE_BLOB SAVE_LOAD_BLOB SAVE_MARK_DIRTY SAVE_CFG_GET SAVE_CFG_SET | Adapt | M2 W1 | Save service decision above applies. No native ABI. |
| Opcode | DATA_TAG_HAS DATA_RECIPE_COUNT DATA_FIND_DEF_ID DATA_CANONICAL_HASH | Plan | P1 P2 M3a | DataV2 service decision above applies. No native ABI. |
| Opcode | DATA_READ_CLOT_SECTION | Exclude | — | DataV2 service decision above applies. No native ABI. |

## Package audit

[Workspace declaration](https://github.com/MarrowMC/marrow/blob/de3ad576be7559d49bb050ff9f54d3a6dbcfe8fd/workspace.blood) · [package sources](https://github.com/MarrowMC/marrow/tree/de3ad576be7559d49bb050ff9f54d3a6dbcfe8fd/packages). The exact workspace-relative paths below are also source locators. For game libraries the transferable feature is usually an observation or an invariant. Implementing those libraries in Fabric would change what the tests measure.

| Family | Source keys | Old decision | Old ID | Earlier proposal or reason |
|---|---|---|---|---|
| Workspace | cli packages/agent/agent | Adapt | M1b M3a | Shared operation registry, authenticated local control, bounded logs, config, health, diagnostics and events. No public HTTP clone. |
| Workspace | packages/agent/bot packages/game/ai | Adapt | A1b | Test actor steering, collision-aware route and jobs. Ordinary mobs retain their AI. |
| Workspace | packages/agent/video | Adapt | C1 | Time-stamped frames, bounded readback, encoder status, no MVID. |
| Workspace | packages/agent/importer | Adapt | P1 | Static archive inspection, import policy, collision and compatibility report, attribution. No pack authoring from third-party JARs. |
| Workspace | packages/agent/launcher | Adapt | M2 M4 | Flat-world staging, assets and runtime prerequisites via Loom, isolated options and screenshots. Exclude Prism writes and account provisioning. |
| Workspace | packages/runtime packages/sdk | Adapt | M3b M6 M7 | Probe, lifecycle, typed adapter manifest and JVM fakes. Exclude Blood compiler/runtime, capabilities as a security sandbox, module slots and arbitrary in-process quarantine. |
| Workspace | packages/core/abi_vtable packages/core/patch packages/core/pack | Exclude | — | Native service ABI, ahead-of-time host patching, fused mmap images and runtime pack reader conflict with standard Fabric delivery. |
| Workspace | packages/core/manifest packages/core/semver packages/core/zip packages/core/mappings | Adapt | P1 M7 | Verify real Loader metadata, mappings, version constraints, archive structure, ownership and resolution. |
| Workspace | packages/core/diag packages/core/http packages/core/wire | Adapt | M1b T2 | Ring overflow, correlated diagnostics, trace export and typed IPC with private transport. No C/JNI compatibility. |
| Workspace | packages/core/bcfg packages/core/expr packages/core/text packages/core/nbt packages/core/save | Adapt | W1 M2 P2 | Bounded predicates, configuration, locales, component and world persistence checks. No Blood config or save codec requirement. |
| Workspace | packages/core/image | Plan | M4 C1 | PNG inspection, metrics, crops, contact sheets and export. |
| Workspace | packages/core/prim packages/core/math packages/engine/sys | Exclude | — | Language primitives, numeric helpers and native OS abstraction remain implementation details. |
| Workspace | packages/core/glsl packages/engine/gl_api packages/engine/gpu | Exclude | — | No GLSL translator, OpenGL backend or shader runtime. Renderer experiments use existing installed packs. |
| Workspace | packages/engine/anim packages/engine/mesh packages/engine/particle packages/engine/audio | Adapt | C1 M4 | Observe animated meshes, particles, sounds and sampled frames. No rendering or audio engine rewrite. |
| Workspace | packages/engine/font packages/engine/input packages/engine/layout packages/engine/theme packages/engine/ui kits/studio kits/vanilla | Adapt | M4 M7 | Test virtual input, scale, layout, clip, rich text, glyph fallback, HUD, overlays and focus. Do not ship replacement fonts, themes or widget kits. |
| Workspace | packages/engine/chunk packages/engine/world_mirror packages/game/world_pool | Adapt | M3a M6 | Side-specific snapshots, raycasts, positions, entities, inventories and exposed port state. No second authoritative world. |
| Workspace | packages/game/cmd packages/game/net packages/game/progress packages/game/combat | Adapt | A1a A1b M6 | Observe commands, sync, stats, advancements, effects, damage, deaths and drops. Keep gameplay authority in the actual server. |
| Workspace | packages/game/component packages/game/content packages/game/craft packages/game/datapack | Adapt | P1 P2 | Effective item and block catalogs, recipes, tags, data and component round trips. No parallel registration system. |
| Workspace | packages/game/graph packages/game/resource packages/game/storage packages/game/thermo | Adapt | B2 M6 | Transfer, routing, multiblock, capacity, heat and network stress checks on observed or explicitly simulated data. No shipped machine simulation. |
| Workspace | packages/game/noise packages/game/worldgen packages/game/portal packages/game/schematic | Adapt | A1a P2 M7 | Bounded structure fixtures, dimension transitions and seeded generation comparisons. Keep existing generation algorithms. |
| Workspace | examples/probe examples/vitals examples/optic | Adapt | M3a B1 C1 | Live mod list, error counters, frame cost, camera zoom and detached capture. Omit a mandatory in-game control drawer, HUD and global shortcuts. |
| Workspace | examples/ember examples/showcase examples/siphon | Adapt | M1a M4 M6 | Reference machines, UI and server sync exercises rather than shipping showcase content. |
| Workspace | mods/jei mods/refinedstorage mods/enderio mods/mekanism mods/laserio | Exclude | — | No recreation or bundled ports. P2/M6 can observe supplied compatible builds, including search, transfer, processing, logistics, storage, wiring and multiblock effects. |
| Workspace | mods/vessel mods/ferrite mods/dynamicfps mods/badopt mods/entitycull mods/hudcache mods/perf_terrain mods/perf_batch mods/perf_startup mods/perf_sim mods/c2me | Exclude | — | Player performance suite, frame pacing, deduplication, culling, HUD caching, terrain, batching, startup, simulation and chunk threading optimisations. B1 measures such changes externally. |
| Workspace | mods/bloodstream | Exclude | — | No post-processing mod, bundled presets or shader pass replacement. C1 can capture the user's renderer. |

## Outside the Blood workspace

- [Java host and bench probe](https://github.com/MarrowMC/marrow/tree/de3ad576be7559d49bb050ff9f54d3a6dbcfe8fd/host). Exclude vanilla injection, Java 8/JNI and Java 25/FFM dual host, custom loaders, native patches, registry proxies, virtual pack and Vessel replacement code. M0–M4 retain process, launch and timing controls. B1 measures the running game. M7 maps versions through separate Fabric adapters. Explicitly omit 1.7.10. The three Marrow versions are reference inputs, not support claims.
- [Live scenario and media plans](https://github.com/MarrowMC/marrow/tree/de3ad576be7559d49bb050ff9f54d3a6dbcfe8fd/tests/e2e). M2/M4 cover boot, authentication denial, shutdown, font and HUD smoke. P2 groups the 29 cases into vanilla menu/HUD, angled models, GUIs, beams and overlays. M6 covers network, machine and persistence assertions through supported adapters. C1/D1 cover the factory, transfer and shader timelines, demo stages, materialised capture manifests and local site media. Do not copy golden images or require the original mods.
- [Benchmark receipts](https://github.com/MarrowMC/marrow/tree/de3ad576be7559d49bb050ff9f54d3a6dbcfe8fd/tests/bench). B1/B2 adapt Java block-entity, startup, FPS, content import, artifact sizes and host matrix measurements. Hardware-specific numbers and named-machine presets remain external inputs.
- [Site and guides](https://github.com/MarrowMC/marrow/tree/de3ad576be7559d49bb050ff9f54d3a6dbcfe8fd/site) and [workflows](https://github.com/MarrowMC/marrow/tree/de3ad576be7559d49bb050ff9f54d3a6dbcfe8fd/.github/workflows). M5/D1 retain tool discoverability, reproducible examples and CI hygiene. Exclude Blood tutorials, website implementation, branding, deployment and hosted analytics. Never publish automatically.

## Secondary operations and observability

Use `--locations` for paths and anchors. These are selectors, metadata fields, fixture names and presets inside already mapped interfaces. Output names do not imply verified measurements. For example the pinned bench encoder emits a literal zero for `java_block_entities`. A Fabric measurement needs a real counter or an explicit unavailable result.

| Family | Source keys | Old decision | Old ID | Earlier proposal or reason |
|---|---|---|---|---|
| State | protocol mc_version mc_code frame dt fps gpu_ms boot_us mod_count clock_mode viewport pos angles dim world_time active_pack quit_requested splash_done active_job_id recording tracing in_world abi_schema_hash dropped_commands ring_counters persistence | Adapt | M2 M3a M4 T2 C1 A1a A1b | Typed core snapshot and optional metrics. Report actual protocol, version and capability flags with unavailable fields identified. |
| State | blocks inventories entities conduits capbanks multiblocks fluids patterns | Adapt | M3a M6 | Page selected fields. Extension payloads must not overwrite core state. |
| State | clot_mmap_us trap_count quarantined_count | Exclude | — | Native loader counters have no stock equivalent. Use distinct JVM and worker fault records. |
| Metrics | boot_us fps frame_ns frame_ms gpu_ms programs_cached programs_compiled frame_min_us frame_p50_us frame_p95_us frame_p99_us frame_max_us frames_total frames_gt_16ms frames_gt_33ms frames_gt_100ms max_frame_us server_p50_us server_p95_us java_block_entities draw_calls mods slot id enabled last_us | Adapt | T2 B1 B2 | Windowed statistics and per-mod attribution with optional rendering adapter. Use stable mod ID instead of native slot number. |
| Metrics | clot_mmap_us clot_bytes traps quarantined | Exclude | — | Report JAR bytes and process errors separately. Never substitute them for native pack or trap metrics. |
| TestTier | Tier0 Tier1 Tier2 Tier3 All | Adapt | M5 | Match tier intent to available test backends and publish the actual execution plan. |
| MvmapAction | Help DumpSingle DumpAll Verify | Adapt | M7 | Help, export and verify one or multiple resolved version maps. |
| CaptureKind | Image Video | Plan | C1 D1 | Select still or clip. |
| CaptureRequires | CoreHud ContentBridge VideoRecord | Adapt | D1 | Check declared HUD, content and video requirements before running stages. |
| SiteAction | cfg act cmd wait pack time click_if_contains wait_until_match | Adapt | C1 D1 | Time-indexed setup, conditional selectors, bounded waits, segments and local outputs. |
| SiteAction | drawer vitals expand_vitals | Exclude | — | Those exact Marrow overlays are absent. Select equivalent client widgets if supplied. |
| BenchAbMode | None ListArms DryRun CheckIdle Summarize InitReceipt Run | Adapt | B2 | Validate, show profiles, preflight host load, stage receipts, execute and summarise. No process killing. |
| BenchAbArm | A B C D E F G H I J K | Adapt | B2 | Profile roles for control, loader, optimised, shader and version runs. Original pack combinations are not shipped. |
| BenchAbMachine | Adais Blade Air | Exclude | — | Named personal machine defaults are not portable. Use explicit host manifests. |
| BenchAbMcVersion | V1_21_1 V26_1_2 V1_7_10 | Adapt | M7 | Version matrix covers separately qualified modern Fabric adapters only. |
| BenchAbGcMode | G1 Zgc | Plan | B2 | Pin supported collector and heap per profile. Separate runs for changed GC. |
| BenchAbJavaSlot | Java25 Java21 Java8 | Adapt | M7 | Resolve compatible project JDKs. Java 8 legacy host excluded. |
| BenchAbDriver | Marrow Probe | Adapt | B1 | Compare fixture-only control and instrumented Fabric configurations. |
| BenchAbCloudMode | Off On | Plan | B2 | Explicit graphics profile with effective cloud setting. |
| Gen200DepFormat | Dep Spec String | Exclude | — | Native dependency encodings replaced with standard Fabric metadata. |
| UpstreamKind | Mekanism EnderIo RefinedStorage Jei LaserIo | Adapt | P1 | Explicit source and policy manifests per archive. Do not carry unrelated release-specific rights assumptions forward. |
| AssetKind | TexturePng TextureMeta Model Blockstate Recipe Lang Tag Sound Other | Plan | P1 | Count and inspect by asset family, including metadata sidecars. |
| PathVerdict | Allowed Excluded SkippedNonAsset | Adapt | P1 | Report accepted paths, exclusions, non-assets and unknowns separately. |

## Workflows within commands and libraries

The [runtime bridge](https://github.com/MarrowMC/marrow/blob/de3ad576be7559d49bb050ff9f54d3a6dbcfe8fd/packages/runtime/bridge.blood#L1782) implements template placement, ticket removal, save and data reload. [Entity attacks](https://github.com/MarrowMC/marrow/blob/de3ad576be7559d49bb050ff9f54d3a6dbcfe8fd/packages/agent/agent/bot_media.blood#L653) can issue direct damage. The [schematic library](https://github.com/MarrowMC/marrow/tree/de3ad576be7559d49bb050ff9f54d3a6dbcfe8fd/packages/game/schematic) has additional offline capabilities. They are not necessarily exposed by the HTTP placement path.

The [capture plan](https://github.com/MarrowMC/marrow/blob/de3ad576be7559d49bb050ff9f54d3a6dbcfe8fd/tests/e2e/capture_plan.json) contains 20 before/after pairs and five single panes. [Benchmark resume](https://github.com/MarrowMC/marrow/blob/de3ad576be7559d49bb050ff9f54d3a6dbcfe8fd/cli/cmd_bench_ab.blood#L11736) preserves completed trials and checks protocol identity. Our paired measurements require restoring complete comparable pairs. See also the [eight property suites](https://github.com/MarrowMC/marrow/blob/de3ad576be7559d49bb050ff9f54d3a6dbcfe8fd/cli/cmd_prop.blood#L2305) and the [running instance discovery code](https://github.com/MarrowMC/marrow/blob/de3ad576be7559d49bb050ff9f54d3a6dbcfe8fd/cli/cmd_drive_mcp_dev_install.blood#L80). In Fabric, observation of a developer-started instance is separate from disposable verification.

| Family | Source keys | Old decision | Old ID | Earlier proposal or reason |
|---|---|---|---|---|
| SiteItem | still video | Plan | D1 C1 | Select the media type before dispatching its action list. |
| Pane | single before after | Plan | D1 P2 | Bind revisions or same-build state transitions to matched setup, verified continuity, differences and preserved state. |
| Recovery | --resume --cooldown-sec | Adapt | B2 | Checkpoint, validate, restore cooldown and idle preconditions. Keep interrupted attempts visible. |
| Property | pack | Exclude | — | Native pack and class patch invariants do not apply to Fabric JARs. |
| Property | manifest zip | Adapt | M6 P1 | Dependency ordering, invalid graph and corrupt archive properties. |
| Property | image video | Adapt | M6 C1 | PNG and timestamp round trips. Omit the native RLE codec. |
| Property | launcher wire text | Adapt | M6 M2 M1b I1 | Reproduce fixture seeds, queue wrap and search recall through the corresponding toolkit modules. |
| Schematic | Schematic.add_block_entity Schematic.add_entity Schematic.new Schematic.with_limit Schematic.voxel_count Schematic.intern_state Schematic.set Schematic.get Schematic.state_at Schematic.non_air_count | Adapt | A1a | Bounded in-memory fixture palette and safe entity data. |
| Schematic | Schematic.rotate_y Schematic.mirror_x Schematic.diff_count | Plan | A1a | Validate transformed and original coordinates, states and difference counts. |
| Schematic | decode_structure_doc decode_structure_nbt encode_structure_nbt | Plan | A1a | Vanilla import/export and world placement checks. |
| Schematic | decode_schematic_auto decode_litematic_doc decode_litematic encode_litematic litematic_bits_per_entry unpack_litematic_bits pack_litematic_bits | Adapt | M7 | Format detection and Litematica round trips on supported variants. Reject lossy unsupported cases. |
| Schematic | decode_sponge_doc decode_sponge encode_sponge_v2 encode_sponge_v3 | Adapt | M7 | Independently qualify v2 and v3 round trips before exposing those codecs. |
