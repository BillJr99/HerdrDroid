## Harness Typed Answer Findings

Based on real captures and existing code:

### Claude
- **Shows typed button**: Yes ("Type something.")
- **On-screen row**: "4. Type something."
- **Key sequence**: Select "Type something." row, type text, Enter

### Codex  
- **Shows typed button**: Yes ("None of the above")
- **On-screen row**: "4. None of the above  Optionally, add details in notes (tab)"
- **Key sequence**: Select "None of the above" row, type text in notes field, Enter

### Grok
- **Shows typed button**: Yes ("z (○) Type your answer here")
- **On-screen row**: "z (○) Type your answer here"
- **Key sequence**: Press "z", type text, Enter

### Copilot
- **Shows typed button**: Yes ("Other (type your answer)")
- **On-screen row**: "Other (type your answer below)"
- **Key sequence**: Select "Other" row first, type text in box, Enter

### OMP
- **Shows typed button**: Yes ("Other: type your own")
- **On-screen row**: "○ Other: type your own"
- **Key sequence**: Select "Other" row, type text, Enter

### OpenCode
- **Shows typed button**: Yes (numbered row with custom text)
- **On-screen row**: "4. a very large striped jungle cat from far away India"
- **Key sequence**: Select numbered row, type text, Enter

### Hermes
- **Shows typed button**: No (no typed row found in captures)
- **On-screen row**: None
- **Key sequence**: STUCK-partial (no proven typed path)

### AGY
- **Shows typed button**: Yes ("4. Write-in...")
- **On-screen row**: "4. Write-in..."
- **Key sequence**: Select "Write-in..." row, type text, Enter