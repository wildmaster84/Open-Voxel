// OpenVoxel Structures — BlockBench plugin
// Import/export OpenVoxel JSON worldgen structures (trees, buildings, etc).
//
// Install: BlockBench -> File -> Plugins -> "Load Plugin from File" -> this file.
//
// Authoring rules:
//   - Work in a Generic Model project.
//   - 1 block = 16 units; keep cubes grid-aligned (default snapping).
//   - A cube spanning N grid cells becomes N blocks (handy for walls).
//   - The model origin (0,0,0) is the structure anchor = ground level,
//     centered inside the base block.
//   - Axes match the game: +X east, +Y up, +Z south.
//   - Name each cube with its block name: oak_log, oak_leaves, stone, ...
//   - Block properties go in the name:  stair[facing=north;half=top]
//   - Prefix ! for replace-always (foundations, trunks):  !oak_log
//   - Overlapping cells: the first cube in the outliner wins.

(function () {

    const PLUGIN_ID = 'openvoxel_structures';
    let importAction, exportAction, texDirAction;

    // ---- game textures -------------------------------------------------
    // Import applies the game's block textures when it can find the
    // textures/blocks folder. Resolution order: folder picked via
    // "Set OpenVoxel Textures Folder", then the default dev-repo location.

    const fs = require('fs');
    const path = require('path');
    const DEFAULT_TEX_DIR = 'D:\\github\\Open-Voxel\\engine\\src\\main\\resources\\textures\\blocks';

    function textureDir() {
        let dir = localStorage.getItem(PLUGIN_ID + '_texdir');
        if (dir && fs.existsSync(dir)) return dir;
        if (fs.existsSync(DEFAULT_TEX_DIR)) return DEFAULT_TEX_DIR;
        return null;
    }

    const texCache = new Map(); // resolved png path -> Texture | 'failed'

    function loadPng(pngPath, texName) {
        if (texCache.has(pngPath)) return texCache.get(pngPath);
        try {
            let tex = new Texture({ name: texName, path: pngPath }).load().add();
            texCache.set(pngPath, tex);
            return tex;
        } catch (e) {
            texCache.set(pngPath, 'failed');
            return 'failed';
        }
    }

    /** Applies <name>.png / <name>_side.png (+ _top / _bottom) to a cube. */
    function applyBlockTexture(cube, block) {
        let dir = textureDir();
        if (!dir) return;
        let pick = (suffix) => {
            let p = path.join(dir, block + suffix + '.png');
            return fs.existsSync(p) ? p : null;
        };
        let sidePath = pick('_side') || pick('');
        if (!sidePath) return;
        let topPath = pick('_top') || sidePath;
        let bottomPath = pick('_bottom') || sidePath;
        let side = loadPng(sidePath, block);
        if (side === 'failed') return;
        let top = loadPng(topPath, block + '_top');
        let bottom = loadPng(bottomPath, block + '_bottom');
        // Box UV: each face maps [0,0,faceW,faceH] so the texture covers the
        // whole face (and multi-cell boxes don't stretch a single texel).
        let sx = cube.to[0] - cube.from[0];
        let sy = cube.to[1] - cube.from[1];
        let sz = cube.to[2] - cube.from[2];
        let setFace = (name, tex, w, h) => {
            let f = cube.faces[name];
            f.texture = tex;
            f.uv = [0, 0, w, h];
        };
        for (let f of ['north', 'south']) setFace(f, side, sx, sy);
        for (let f of ['east', 'west']) setFace(f, side, sz, sy);
        setFace('up', top !== 'failed' ? top : side, sx, sz);
        setFace('down', bottom !== 'failed' ? bottom : side, sx, sz);
    }

    function pickTextureDir() {
        Blockbench.import({
            type: 'PNG inside the textures/blocks folder',
            extensions: ['png'],
            readtype: 'text',
        }, function (files) {
            if (!files.length) return;
            let p = files[0].path.replace(/\//g, '\\');
            let dir = p.substring(0, p.lastIndexOf('\\'));
            localStorage.setItem(PLUGIN_ID + '_texdir', dir);
            Blockbench.showQuickMessage('OpenVoxel textures folder: ' + dir, 3000);
        });
    }

    // ---- name encoding -------------------------------------------------

    function encodeName(block, props, replaceAlways) {
        let name = (replaceAlways ? '!' : '') + block;
        if (props && Object.keys(props).length) {
            name += '[' + Object.entries(props).map(([k, v]) => k + '=' + v).join(';') + ']';
        }
        return name;
    }

    function decodeName(raw) {
        let name = (raw || 'stone').trim();
        let replaceAlways = name.startsWith('!');
        if (replaceAlways) name = name.substring(1);
        let props = null;
        let bracket = name.indexOf('[');
        if (bracket >= 0 && name.endsWith(']')) {
            let inner = name.substring(bracket + 1, name.length - 1);
            name = name.substring(0, bracket);
            props = {};
            for (let pair of inner.split(';')) {
                let eq = pair.indexOf('=');
                if (eq < 0) continue;
                let k = pair.substring(0, eq).trim();
                let v = pair.substring(eq + 1).trim();
                if (v === 'true') v = true;
                else if (v === 'false') v = false;
                else if (v !== '' && !isNaN(Number(v))) v = Number(v);
                props[k] = v;
            }
        }
        return [name.trim() || 'stone', props, replaceAlways];
    }

    // ---- import ---------------------------------------------------------

    function importStructure() {
        Blockbench.import({
            type: 'OpenVoxel Structure',
            extensions: ['json'],
            readtype: 'text',
        }, function (files) {
            try {
                loadStructure(JSON.parse(files[0].content), files[0].name);
            } catch (e) {
                Blockbench.showMessageBox({
                    title: 'Import failed',
                    message: 'Not a valid OpenVoxel structure: ' + e.message,
                });
            }
        });
    }

    function loadStructure(data, fileName) {
        if (!data || !Array.isArray(data.blocks)) throw new Error('missing "blocks" array');
        newProject(Formats.free);
        Project.name = data.name || (fileName || 'structure').replace(/\.json$/i, '');
        Project.openvoxel_meta = {
            group: data.group || '',
            rotate: !!data.rotate,
            onlyReplaceAir: data.onlyReplaceAir !== false,
            worldgen: data.worldgen || {},
        };
        Undo.initEdit({ outliner: true });
        let skipped = 0;
        for (let b of data.blocks) {
            if (!b || !Array.isArray(b.pos) || b.pos.length !== 3 || !b.block) { skipped++; continue; }
            // -8 in x/z: the origin is the CENTER of the anchor block,
            // so cell 0 spans [-8, 8] and structures look centered.
            let cube = new Cube({
                name: encodeName(String(b.block), b.properties, b.replace === 'always'),
                from: [b.pos[0] * 16 - 8, b.pos[1] * 16, b.pos[2] * 16 - 8],
                to: [b.pos[0] * 16 + 8, (b.pos[1] + 1) * 16, b.pos[2] * 16 + 8],
            }).init();
            applyBlockTexture(cube, String(b.block));
        }
        Undo.finishEdit('Import OpenVoxel structure');
        Canvas.updateAll();
        if (!textureDir())
            Blockbench.showQuickMessage('Textures folder not found — use File > Set OpenVoxel Textures Folder', 4000);
        Blockbench.showQuickMessage(
            'Imported ' + (data.blocks.length - skipped) + ' blocks' + (skipped ? ' (' + skipped + ' skipped)' : ''), 2500);
    }

    // ---- export ---------------------------------------------------------

    function exportStructure() {
        if (!Project || Format.id !== 'free') {
            Blockbench.showQuickMessage('Open a Generic Model project first', 2500);
            return;
        }
        if (!Cube.all.length) {
            Blockbench.showQuickMessage('Nothing to export — add some cubes', 2500);
            return;
        }
        let meta = Project.openvoxel_meta || {};
        let wg = meta.worldgen || {};
        new Dialog({
            id: PLUGIN_ID + '_export',
            title: 'Export OpenVoxel Structure',
            width: 520,
            form: {
                info: { type: 'info', text: 'Cube name = block name. Properties: stair[facing=north;half=top]. Prefix ! = replace always.' },
                name: { label: 'Name', type: 'input', value: Project.name || 'my_structure' },
                group: { label: 'Group (variant pool)', type: 'input', value: meta.group || '' },
                rotate: { label: 'Random 90° rotation', type: 'checkbox', value: !!meta.rotate },
                onlyReplaceAir: { label: 'Only replace air', type: 'checkbox', value: meta.onlyReplaceAir !== false },
                chance: { label: 'Chance per column', type: 'number', value: wg.chance != null ? wg.chance : 0.002, min: 0, max: 1, step: 0.0005 },
                forestChance: { label: 'Forest chance (0 = off)', type: 'number', value: wg.forestChance || 0, min: 0, max: 1, step: 0.005 },
                ground: { label: 'Ground blocks (comma list)', type: 'input', value: (wg.ground || []).join(',') },
                minY: { label: 'Min Y', type: 'number', value: wg.minY != null ? wg.minY : 1, min: 0, max: 511, step: 1 },
                maxY: { label: 'Max Y', type: 'number', value: wg.maxY != null ? wg.maxY : 511, min: 0, max: 511, step: 1 },
                minTemp: { label: 'Min temperature', type: 'number', value: wg.minTemp != null ? wg.minTemp : -2, min: -1, max: 1, step: 0.05 },
                maxTemp: { label: 'Max temperature', type: 'number', value: wg.maxTemp != null ? wg.maxTemp : 2, min: -1, max: 1, step: 0.05 },
            },
            onConfirm: function (form) {
                this.hide();
                buildAndSave(form);
            },
        }).show();
    }

    function buildAndSave(f) {
        // Voxelize cubes onto the block grid; first cube wins per cell.
        let cells = new Map();
        let offGrid = 0, degenerate = 0;
        for (let cube of Cube.all) {
            let [block, props, replaceAlways] = decodeName(cube.name);
            // +8 in x/z undoes the import centering (origin = anchor center).
            let lo = [Math.round((cube.from[0] + 8) / 16), Math.round(cube.from[1] / 16), Math.round((cube.from[2] + 8) / 16)];
            let hi = [Math.round((cube.to[0] + 8) / 16), Math.round(cube.to[1] / 16), Math.round((cube.to[2] + 8) / 16)];
            let aligned = [0, 1, 2].every(i =>
                Math.abs(cube.from[i] - (lo[i] * 16 - (i === 1 ? 0 : 8))) < 0.01 &&
                Math.abs(cube.to[i] - (hi[i] * 16 - (i === 1 ? 0 : 8))) < 0.01);
            if (!aligned) offGrid++;
            if (hi[0] <= lo[0] || hi[1] <= lo[1] || hi[2] <= lo[2]) { degenerate++; continue; }
            for (let x = lo[0]; x < hi[0]; x++)
                for (let y = lo[1]; y < hi[1]; y++)
                    for (let z = lo[2]; z < hi[2]; z++) {
                        let key = x + ',' + y + ',' + z;
                        if (!cells.has(key)) cells.set(key, { pos: [x, y, z], block, props, replaceAlways });
                    }
        }
        if (!cells.size) {
            Blockbench.showQuickMessage('All cubes were zero-size — nothing to export', 2500);
            return;
        }

        let blocks = [...cells.values()].map(c => {
            let o = { pos: c.pos, block: c.block };
            if (c.replaceAlways) o.replace = 'always';
            if (c.props) o.properties = c.props;
            return o;
        });
        // Runtime writes in JSON order: replace-always blocks first so
        // air-only blocks (leaves etc.) yield to trunks/foundations.
        blocks.sort((a, b) => (b.replace === 'always' ? 1 : 0) - (a.replace === 'always' ? 1 : 0));

        let wg = { chance: f.chance };
        if (f.forestChance > 0) wg.forestChance = f.forestChance;
        let ground = f.ground.split(',').map(s => s.trim()).filter(s => s);
        if (ground.length) wg.ground = ground;
        if (f.minY > 1) wg.minY = f.minY;
        if (f.maxY < 511) wg.maxY = f.maxY;
        if (f.minTemp > -2) wg.minTemp = f.minTemp;
        if (f.maxTemp < 2) wg.maxTemp = f.maxTemp;

        let out = {
            name: f.name,
            group: f.group || f.name,
            onlyReplaceAir: !!f.onlyReplaceAir,
            worldgen: wg,
            blocks,
        };
        if (f.rotate) out.rotate = true;

        // Remember for the next export / round-trip.
        Project.openvoxel_meta = {
            group: f.group, rotate: !!f.rotate, onlyReplaceAir: !!f.onlyReplaceAir,
            worldgen: {
                chance: f.chance, forestChance: f.forestChance || undefined,
                ground: ground.length ? ground : undefined,
                minY: f.minY, maxY: f.maxY, minTemp: f.minTemp, maxTemp: f.maxTemp,
            },
        };
        Project.name = f.name;

        Blockbench.export({
            type: 'OpenVoxel Structure',
            extensions: ['json'],
            name: f.name,
            content: JSON.stringify(out, null, 2),
            savetype: 'text',
        });
        if (offGrid || degenerate) {
            Blockbench.showQuickMessage(
                'Exported ' + blocks.length + ' blocks — warning: ' + offGrid + ' off-grid, '
                + degenerate + ' zero-size cube(s)', 3500);
        }
    }

    // ---- registration ---------------------------------------------------

    Plugin.register(PLUGIN_ID, {
        title: 'OpenVoxel Structures',
        author: 'OpenVoxel',
        description: 'Import and export OpenVoxel JSON worldgen structures (trees, buildings, village pieces).',
        version: '1.0.0',
        variant: 'desktop',
        onload() {
            importAction = new Action(PLUGIN_ID + '_import', {
                name: 'Import OpenVoxel Structure',
                description: 'Load an OpenVoxel structure JSON as grid cubes',
                icon: 'fa-file-import',
                category: 'file',
                click: importStructure,
            });
            exportAction = new Action(PLUGIN_ID + '_export', {
                name: 'Export OpenVoxel Structure',
                description: 'Export cubes as an OpenVoxel structure JSON',
                icon: 'fa-file-export',
                category: 'file',
                click: exportStructure,
            });
            texDirAction = new Action(PLUGIN_ID + '_texdir', {
                name: 'Set OpenVoxel Textures Folder',
                description: 'Pick any PNG inside the game\'s textures/blocks folder',
                icon: 'fa-image',
                category: 'file',
                click: pickTextureDir,
            });
            MenuBar.menus.file.addAction(importAction, 20);
            MenuBar.menus.file.addAction(exportAction, 20);
            MenuBar.menus.file.addAction(texDirAction, 20);
        },
        onunload() {
            importAction.delete();
            exportAction.delete();
            texDirAction.delete();
        },
    });
})();
