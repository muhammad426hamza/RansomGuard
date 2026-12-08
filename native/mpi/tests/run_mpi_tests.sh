#!/usr/bin/env bash
set -euo pipefail

script_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
repo_root="$(cd -- "$script_dir/../../.." && pwd)"
build_dir="${RG_BUILD_DIR:-$repo_root/native/cuda/build/mpi-cpu}"

cmake -S "$repo_root/native/cuda" -B "$build_dir" \
  -DCMAKE_BUILD_TYPE=Release -DRG_ENABLE_CUDA=OFF -DRG_ENABLE_MPI=ON
cmake --build "$build_dir" --parallel "${RG_BUILD_JOBS:-2}"

RG_MPI_WORKER="$build_dir/rg_mpi_json_worker" \
RG_MPI_SYNTHETIC_WORKER="$build_dir/rg_mpi_synthetic_worker" \
RG_CPU_WORKER="$build_dir/rg_json_worker" \
python3 "$script_dir/test_mpi_worker.py"
