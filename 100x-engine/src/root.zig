//! The Meshlit 100x engine.
//!
//! A port of the `100x-engineer-skill` workflow engine, in Zig.
//!
//! Upstream is MIT licensed and lives at
//! <https://github.com/DeadInternetStudios/100x-engineer-skill>, built
//! from Cursor's `pstack`. This port keeps the rules and replaces the
//! mechanisms: the Node tool runs a browser and a shell, while this
//! engine runs against the desktop host's own workspace and terminal.
//!
//! The port is verified by differential execution, not by reading the
//! prose: `scripts/check-100x-parity.sh` runs the same inputs through
//! upstream's Node implementation and through this one, and requires
//! the verdicts to be identical.

const std = @import("std");

pub const model = @import("model.zig");
pub const message = @import("message.zig");
pub const look_first = @import("look-first.zig");
pub const verify = @import("verify.zig");
pub const ledger = @import("ledger.zig");
pub const run = @import("run.zig");
pub const shape_check = @import("shape-check.zig");
pub const entry = @import("entry.zig");
pub const host_abi = @import("host-abi.zig");

test {
    _ = model;
    _ = message;
    _ = look_first;
    _ = verify;
    _ = ledger;
    _ = run;
    _ = shape_check;
    _ = entry;
    _ = host_abi;
}
