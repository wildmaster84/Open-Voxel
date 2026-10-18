# Generates the custom oak variants as structure JSONs (one-off tool).
function Jitter($x,$y,$z) {
    $h = ($x * 73856093) -bxor ($y * 19349663) -bxor ($z * 83492791)
    return ([Math]::Abs($h) % 1000) / 1000.0 * 0.30
}
function Cluster($blocks, $cx,$cy,$cz, $rx,$ry,$rz) {
    $x0 = [Math]::Floor($cx-$rx-1); $x1 = [Math]::Ceiling($cx+$rx+1)
    $y0 = [Math]::Floor($cy-$ry-1); $y1 = [Math]::Ceiling($cy+$ry+1)
    $z0 = [Math]::Floor($cz-$rz-1); $z1 = [Math]::Ceiling($cz+$rz+1)
    for ($x=$x0; $x -le $x1; $x++) { for ($y=$y0; $y -le $y1; $y++) { for ($z=$z0; $z -le $z1; $z++) {
        $v = (($x-$cx)*($x-$cx))/($rx*$rx) + (($y-$cy)*($y-$cy))/($ry*$ry) + (($z-$cz)*($z-$cz))/($rz*$rz)
        if ($v -le 1.0 + (Jitter $x $y $z) - 0.12) {
            $blocks.Add(@($x,$y,$z))
        }
    }}}
}
function Emit($name, $logs, $leafCells) {
    $logSet = @{}
    foreach ($l in $logs) { $logSet["$($l[0]),$($l[1]),$($l[2])"] = $true }
    $seen = @{}
    $lines = New-Object System.Collections.Generic.List[string]
    foreach ($l in $logs) {
        $axis = $l[3]
        $prop = if ($axis) { ', "properties": {"axis": "' + $axis + '"}' } else { '' }
        $lines.Add('    {"pos": [' + ($l[0..2] -join ', ') + '], "block": "oak_log", "replace": "always"' + $prop + '},')
    }
    foreach ($c in $leafCells) {
        $k = "$($c[0]),$($c[1]),$($c[2])"
        if ($logSet.ContainsKey($k) -or $seen.ContainsKey($k)) { continue }
        $seen[$k] = $true
        $lines.Add('    {"pos": [' + ($c -join ', ') + '], "block": "oak_leaves"},')
    }
    $blockLines = ($lines -join "`n").TrimEnd(',')
    $json = @"
{
  "name": "$name",
  "group": "oak_tree",
  "onlyReplaceAir": true,
  "worldgen": {
    "chance": 0.012,
    "forestChance": 0.055,
    "ground": ["grass", "snowy_grass"],
    "minY": 96,
    "maxY": 180
  },
  "blocks": [
$blockLines
  ]
}
"@
    [System.IO.File]::WriteAllText("D:\github\Open-Voxel\structures\$name.json", $json, (New-Object System.Text.UTF8Encoding($false)))
    "$name.json: $($logs.Count) logs, $($seen.Count) leaves"
}

# ---- oak_branchy: trunk 5 + three limbs, clusters on branch tips ----
$leaves = New-Object System.Collections.Generic.List[object]
Cluster $leaves 0 5.5 0  1.9 1.4 1.9    # crown
Cluster $leaves 2.5 4 0  1.7 1.2 1.7    # +x tip
Cluster $leaves (-2.5) 5 0 1.7 1.2 1.7   # -x tip
Cluster $leaves 0 5 2.5  1.7 1.2 1.7   # +z tip
$logs = @(
    @(0,0,0), @(0,1,0), @(0,2,0), @(0,3,0), @(0,4,0),
    @(1,3,0,'x'), @(2,3,0,'x'),
    @(-1,4,0,'x'), @(-2,4,0,'x'),
    @(0,4,1,'z'), @(0,4,2,'z')
)
Emit "oak_branchy" $logs $leaves

# ---- oak_tall: trunk 8, narrow stacked linden canopy ----
$leaves = New-Object System.Collections.Generic.List[object]
Cluster $leaves 0 6 0  2.0 1.7 2.0
Cluster $leaves 0 8.5 0  1.4 1.8 1.4
$logs = @(@(0,0,0), @(0,1,0), @(0,2,0), @(0,3,0), @(0,4,0), @(0,5,0), @(0,6,0), @(0,7,0))
Emit "oak_tall" $logs $leaves

# ---- oak_wide: trunk 3, big flat shade canopy ----
$leaves = New-Object System.Collections.Generic.List[object]
Cluster $leaves 0 4 0  3.5 1.6 3.5
Cluster $leaves 0 5 0  1.8 1.0 1.8
$logs = @(@(0,0,0), @(0,1,0), @(0,2,0), @(1,2,0,'x'), @(0,2,-1,'z'))
Emit "oak_wide" $logs $leaves
