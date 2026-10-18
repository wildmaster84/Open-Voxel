# Building Open-Voxel (and why Eclipse sometimes can't)

## The dependency chain

```
openvoxel-parent (pom)
  └─ engine ──────────────┐
       └─ OpenVoxel-Server │  (separate repo, depends on engine from ~/.m2)
            └─ client ◄────┘  (depends on BOTH engine and server — singleplayer
                               embeds the server over loopback)
```

Because the client depends on the server and the server lives in another
repo, a standalone build only works if `~/.m2` already contains the parent
pom, the engine, and the server at the version you're building.

## CLI builds (always work)

From `D:\github\Open-Voxel` after ANY version change:

```
mvn install -DskipTests          :: installs parent + engine + client to .m2
```

Then from `D:\github\OpenVoxel-Server`:

```
mvn install -DskipTests          :: resolves engine from .m2, installs server
```

Order matters: parent+engine first, server second, client last. If a build
complains that `openvoxel-parent:pom:X was not found ... failure was cached`,
the parent pom was never installed (`mvn install -pl engine` alone does NOT
install it) — run the root `mvn install` above, and add `-U` to the failing
build once to clear the cached miss.

## Eclipse (m2e) — the permanent fix

The "can't build in Eclipse after a version bump" problem happens when
modules are imported as separate projects: m2e then resolves cross-module
deps from `~/.m2` only, and the new version isn't there yet.

Fix (one-time setup):

1. File → Import → Existing Maven Projects → select `D:\github\Open-Voxel\pom.xml`
   (the ROOT — it pulls in engine + client together).
2. Same again for `D:\github\OpenVoxel-Server\pom.xml`, into the SAME workspace.
3. With both roots in one workspace, m2e **workspace resolution** links
   engine/server/client by groupId:artifactId and ignores versions entirely —
   bumps stop breaking anything. (If a project still resolves from .m2:
   right-click it → Maven → make sure "Resolve dependencies from Workspace
   projects" is on, then Maven → Update Project / Alt+F5.)

## Version bump checklist (release day)

1. `Open-Voxel/pom.xml`: parent `<version>` (children inherit it; the client
   parent-ref must match — `mvn versions:set -DnewVersion=X` does both).
2. `OpenVoxel-Server/pom.xml`: `<version>` AND `<openvoxel.version>` property
   (the property drives the engine dependency — they must stay in lockstep;
   they drifted once and the engine dep sat on a stale 0.0.8-SNAPSHOT).
3. `mvn install -DskipTests` in Open-Voxel, then in OpenVoxel-Server.
4. Eclipse: Alt+F5 on all three projects (only needed if workspace
   resolution is off).
