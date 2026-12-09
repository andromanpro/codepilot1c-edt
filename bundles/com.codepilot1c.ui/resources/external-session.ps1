$ErrorActionPreference = 'Stop'
$OutputEncoding = [System.Text.UTF8Encoding]::new($false)
[Console]::OutputEncoding = $OutputEncoding
$program = $env:EDF_CHAT_PROGRAM
$modelProfile = $env:EDF_CHAT_PROFILE
$question = $env:EDF_CHAT_PROMPT
$kind = $env:EDF_CHAT_KIND
Remove-Item Env:EDF_CHAT_PROMPT
Write-Host ("Проект: {0}   Подключение: {1}" -f (Get-Location), $modelProfile)
$session = $null
do {
    $usageSeen = $false
    if ($kind -eq 'glm') {
        $arguments = @('run', '--model', ("zai-coding-plan/" + $modelProfile), '--format', 'json')
        if ($session) { $arguments += @('--session', $session) }
        $arguments += @('--', $question)
    } else {
        $arguments = @('--profile', $modelProfile, '--json')
        if ($session) { $arguments += @('--session-id', $session) }
        $arguments += '-'
    }
    & {
        if ($kind -eq 'dsh') { $question | & $program @arguments }
        else { & $program @arguments }
    } | ForEach-Object {
        try { $event = $_ | ConvertFrom-Json -ErrorAction Stop } catch { Write-Host $_; return }
        if ($kind -eq 'glm') {
            if ($event.sessionID) { $session = $event.sessionID }
            if ($event.type -eq 'text' -and $event.part.text) { Write-Host $event.part.text }
        }
        if ($event.type -eq 'session') { $session = $event.sessionId }
        if ($event.type -eq 'final') { Write-Host $event.text }
        if ($event.type -eq 'error') { Write-Host $event.message }
        if ($event.usage) {
            $usageSeen = $true
            if ($null -ne $event.usage.cacheReadTokens) { Write-Host ("Из кеша: {0}" -f $event.usage.cacheReadTokens) }
            else { Write-Host 'Кеш: провайдер не сообщил' }
        }
    }
    if ($kind -eq 'dsh' -and -not $usageSeen) { Write-Host 'Кеш: провайдер не сообщил' }
    if ($LASTEXITCODE -ne 0) { Write-Host 'Агент завершил запрос с ошибкой. Проверьте авторизацию выбранного профиля.' }
    if (-not $session) { Read-Host 'Сессия ещё не создана. Enter для выхода'; break }
    $question = Read-Host 'Следующее сообщение (Enter для выхода)'
} while ($question)
