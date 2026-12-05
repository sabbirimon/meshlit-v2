const std = @import("std");

pub fn build(b: *std.Build) void {
    const target = b.standardTargetOptions(.{});
    const optimize = b.standardOptimizeOption(.{});

    // The engine itself: a static library the desktop app links
    // against, and the parity harness links against too.
    const engine_module = b.createModule(.{
        .root_source_file = b.path("src/root.zig"),
        .target = target,
        .optimize = optimize,
    });
    const engine = b.addLibrary(.{
        .name = "hundredx",
        .root_module = engine_module,
    });
    b.installArtifact(engine);

    // The shared library the desktop host loads.
    //
    // It carries the JNI entry points and the C ABI behind them, so
    // a host can call the engine without a C toolchain of its own.
    // The build script `scripts/build-desktop-100x.py` copies the
    // result into the desktop app's resources folder and writes the
    // checksum manifest the host verifies before it calls anything.
    const shared_module = b.createModule(.{
        .root_source_file = b.path("src/host-dispatch.zig"),
        .target = target,
        .optimize = optimize,
        .link_libc = true,
    });
    const shared = b.addLibrary(.{
        .name = "meshlit_100x",
        .root_module = shared_module,
        .linkage = .dynamic,
    });
    b.installArtifact(shared);

    // The command-line driver used by the differential parity harness.
    // It reads a run entry as JSON on stdin and writes the final
    // message on stdout, which is exactly what the harness needs to
    // compare against upstream's `chatSummary`.
    const cli_module = b.createModule(.{
        .root_source_file = b.path("src/cli.zig"),
        .target = target,
        .optimize = optimize,
    });
    const cli = b.addExecutable(.{
        .name = "hundredx",
        .root_module = cli_module,
    });
    b.installArtifact(cli);

    const run_cmd = b.addRunArtifact(cli);
    run_cmd.step.dependOn(b.getInstallStep());
    run_cmd.addPassthruArgs();
    const run_step = b.step("run", "Run the engine driver");
    run_step.dependOn(&run_cmd.step);

    // The shape checker: the property check over every mix of
    // optional data a run can have.
    const shape_module = b.createModule(.{
        .root_source_file = b.path("src/shape-cli.zig"),
        .target = target,
        .optimize = optimize,
    });
    const shape_cli = b.addExecutable(.{
        .name = "hundredx-shape",
        .root_module = shape_module,
    });
    b.installArtifact(shape_cli);
    const shape_run = b.addRunArtifact(shape_cli);
    const shape_step = b.step("shape", "Check the shape of the final message");
    shape_step.dependOn(&shape_run.step);

    const unit_tests = b.addTest(.{
        .root_module = b.createModule(.{
            .root_source_file = b.path("src/root.zig"),
            .target = target,
            .optimize = optimize,
        }),
    });
    const run_unit_tests = b.addRunArtifact(unit_tests);
    const test_step = b.step("test", "Run the unit tests");
    test_step.dependOn(&run_unit_tests.step);

    // The fixture suite: the upstream red fixtures must all be
    // rejected, and the green one must all be accepted.
    const fixture_module = b.createModule(.{
        .root_source_file = b.path("src/fixtures_test.zig"),
        .target = target,
        .optimize = optimize,
    });
    fixture_module.addImport("hundredx", engine_module);
    const fixture_tests = b.addTest(.{ .root_module = fixture_module });
    const run_fixture_tests = b.addRunArtifact(fixture_tests);
    const fixture_step = b.step("test-fixtures", "Run the fixture suite");
    fixture_step.dependOn(&run_fixture_tests.step);

    // The differential parity harness: the same run entry goes to the
    // Zig engine and to upstream's Node `chatSummary`, and the two
    // messages must match byte for byte.
    //
    // It needs the upstream checkout, which CI may not have, so the
    // step says so and passes when the checkout is missing rather than
    // failing the build. A machine that does have it gets the real
    // comparison.
    const parity = b.addSystemCommand(&.{ "bash", "../scripts/check-100x-parity.sh" });
    parity.has_side_effects = true;
    const parity_step = b.step("parity", "Compare the final message against upstream's Node implementation");
    parity_step.dependOn(&parity.step);

    // Everything, in one step, the way CI wants it.
    const check_step = b.step("check", "Run the unit tests and the fixture suite");
    check_step.dependOn(&run_unit_tests.step);
    check_step.dependOn(&run_fixture_tests.step);
    check_step.dependOn(&parity.step);
    check_step.dependOn(&shape_run.step);
}
