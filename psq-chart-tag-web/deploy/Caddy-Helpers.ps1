function Get-ChartTagCaddyText {
    param([string]$Text, [string]$Domain, [string]$BasePath, [int]$Port)
    if ($Domain -notmatch '^[a-zA-Z0-9.-]+$' -or $BasePath -notmatch '^/[a-z0-9/_-]+/$' -or $Port -lt 1024 -or $Port -gt 65535) { throw 'Invalid route settings.' }
    $pattern = '(?m)^[\t ]*' + [regex]::Escape($Domain) + '[\t ]*\{'
    $sites = [regex]::Matches($Text, $pattern)
    if ($sites.Count -ne 1) { throw "Expected one standalone $Domain site block in Caddyfile. No configuration was changed." }
    $open = $sites[0].Index + $sites[0].Length - 1
    $depth = 1; $quoted = $false; $comment = $false; $escaped = $false; $end = -1
    for ($i = $open + 1; $i -lt $Text.Length; $i++) {
        $ch = $Text[$i]
        if ($ch -eq "`n") { $comment = $false }
        if ($comment) { continue }
        if ($quoted) {
            if ($escaped) { $escaped = $false; continue }
            if ($ch -eq '\') { $escaped = $true; continue }
            if ($ch -eq '"') { $quoted = $false }; continue
        }
        if ($ch -eq '#') { $comment = $true; continue }
        if ($ch -eq '"') { $quoted = $true; continue }
        if ($ch -eq '{') { $depth++ }
        if ($ch -eq '}') { $depth--; if ($depth -eq 0) { $end = $i; break } }
    }
    if ($end -lt 0) { throw 'Cannot locate the end of the PSQ site block.' }
    $body = $Text.Substring($open + 1, $end - $open - 1)
    $marker = '(?ms)^[\t ]*# BEGIN PSQ CHART TAG TOOL\r?\n.*?^[\t ]*# END PSQ CHART TAG TOOL[\t ]*(?:\r?\n)?'
    $allMarkers = [regex]::Matches($Text, '# BEGIN PSQ CHART TAG TOOL').Count
    $bodyMarkers = [regex]::Matches($body, $marker).Count
    if ($allMarkers -ne $bodyMarkers -or $bodyMarkers -gt 1) { throw 'Unexpected chart tag route markers. Review Caddyfile manually.' }
    $body = [regex]::Replace($body, $marker, '')
    $newline = if ($Text.Contains("`r`n")) { "`r`n" } else { "`n" }
    $block = @(
        '    # BEGIN PSQ CHART TAG TOOL',
        ('    @psqChartTagTool path {0} {1}*' -f $BasePath.TrimEnd('/'), $BasePath),
        '    handle @psqChartTagTool {',
        ('        reverse_proxy 127.0.0.1:{0} {{' -f $Port),
        '            flush_interval -1',
        '        }',
        '    }',
        '    # END PSQ CHART TAG TOOL'
    ) -join $newline
    return $Text.Substring(0, $open + 1) + $newline + $block + $newline + $body.TrimStart([char[]]"`r`n") + $Text.Substring($end)
}
