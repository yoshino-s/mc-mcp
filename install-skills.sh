#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SKILLS_SRC="${SCRIPT_DIR}/skills"
TARGET_DIR="${1:-${HOME}/.agents/skills}"

mkdir -p "${TARGET_DIR}"

for skill_dir in "${SKILLS_SRC}"/*; do
    if [ -d "${skill_dir}" ] && [ -f "${skill_dir}/SKILL.md" ]; then
        name="$(basename "${skill_dir}")"
        dest="${TARGET_DIR}/${name}"
        ln -sfn "${skill_dir}" "${dest}"
        echo "Linked skill: ${name} -> ${dest}"
    fi
done
