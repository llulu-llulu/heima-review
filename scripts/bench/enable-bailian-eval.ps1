# Configure the repository secret from this session and rerun the checked-in evaluation.
# Run in a PowerShell session signed in to GitHub CLI with repository admin access.
$ErrorActionPreference = 'Stop'
$repo = 'llulu-llulu/heima-review'
$branch = 'feature/dining-orders-rag'
if ([string]::IsNullOrWhiteSpace($env:DASHSCOPE_API_KEY)) {
    throw 'Set DASHSCOPE_API_KEY in this PowerShell session before starting.'
}
$runs = gh run list --repo $repo --branch $branch --event push --limit 100 --json databaseId,workflowName
if ($LASTEXITCODE -ne 0) { throw 'Cannot read GitHub Actions runs.' }
$runId = ($runs | ConvertFrom-Json | Where-Object workflowName -eq 'Dining retrieval evaluation' | Select-Object -First 1).databaseId
if (!$runId) { throw 'No evaluation run exists on the dining branch.' }
$env:DASHSCOPE_API_KEY | gh secret set DASHSCOPE_API_KEY --repo $repo
if ($LASTEXITCODE -ne 0) { throw 'GitHub did not save the repository secret.' }
gh run rerun $runId --repo $repo
if ($LASTEXITCODE -ne 0) { throw 'The secret was saved but the workflow did not restart.' }
gh run watch $runId --repo $repo --exit-status
exit $LASTEXITCODE
