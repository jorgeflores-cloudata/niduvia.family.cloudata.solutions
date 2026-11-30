# Rasterizes the same vector paths as web/logo.svg for the Windows ICO resource.
Add-Type -AssemblyName System.Drawing
$bitmap = New-Object System.Drawing.Bitmap 64,64
$g = [System.Drawing.Graphics]::FromImage($bitmap)
$g.SmoothingMode = [System.Drawing.Drawing2D.SmoothingMode]::AntiAlias
$g.Clear([System.Drawing.Color]::Transparent)
$rounded = New-Object System.Drawing.Drawing2D.GraphicsPath
$rounded.AddArc(0,0,40,40,180,90); $rounded.AddArc(24,0,40,40,270,90)
$rounded.AddArc(24,24,40,40,0,90); $rounded.AddArc(0,24,40,40,90,90); $rounded.CloseFigure()
$blue = New-Object System.Drawing.SolidBrush ([System.Drawing.ColorTranslator]::FromHtml('#3157d5'))
$g.FillPath($blue,$rounded)
$pen = New-Object System.Drawing.Pen ([System.Drawing.Color]::White),3
$pen.StartCap = $pen.EndCap = [System.Drawing.Drawing2D.LineCap]::Round
$pen.LineJoin = [System.Drawing.Drawing2D.LineJoin]::Round
$nest = New-Object System.Drawing.Drawing2D.GraphicsPath
$nest.AddBezier(17,33,19,44,26,50,32,50); $nest.AddBezier(32,50,38,50,45,44,47,33)
$nest.StartFigure(); $nest.AddLine(20,40,44,40); $nest.StartFigure(); $nest.AddLine(24,46,40,46)
$g.DrawPath($pen,$nest)
$plant = New-Object System.Drawing.Drawing2D.GraphicsPath
$plant.AddLine(32,34,32,18); $plant.AddBezier(32,18,41,18,45,22,43,27)
$plant.AddBezier(43,27,41,31,36,32,32,31); $plant.StartFigure()
$plant.AddBezier(32,28,25,28,21,24,22,18); $plant.AddBezier(22,18,29,18,32,21,32,26)
$g.DrawPath($pen,$plant)
$icon = [System.Drawing.Icon]::FromHandle($bitmap.GetHicon())
$output = Join-Path $PSScriptRoot 'Niduvia.Agent\niduvia.ico'
$file = [System.IO.File]::Create($output)
try { $icon.Save($file) } finally { $file.Dispose();$icon.Dispose();$plant.Dispose();$nest.Dispose();$pen.Dispose();$blue.Dispose();$rounded.Dispose();$g.Dispose();$bitmap.Dispose() }
Write-Output $output
