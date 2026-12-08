#!/usr/bin/env python3
"""Safe integration tests for the real MPI worker; all inputs are in memory."""

import base64
import json
import os
import subprocess
import unittest
from pathlib import Path


ROOT = Path(__file__).resolve().parents[3]
DEFAULT_MPI_WORKER = ROOT / "native" / "cuda" / "build" / "mpi-cpu" / "rg_mpi_json_worker"
DEFAULT_SYNTHETIC_WORKER = ROOT / "native" / "cuda" / "build" / "mpi-cpu" / "rg_mpi_synthetic_worker"
DEFAULT_CPU_WORKER = ROOT / "native" / "cuda" / "build" / "mpi-cpu" / "rg_json_worker"
def request(events):
    return {"schemaVersion": 1, "messageType": "ANALYSIS_REQUEST", "events": events}


def event(event_type, payload=None):
    return {"eventType": event_type, "payloadJson": json.dumps(payload or {}, separators=(",", ":"))}


def distributed_fixture():
    raw_samples = [b"", b"a" * 7, bytes(range(32)), bytes(range(256)) * 4,
                   b"ransomguard benign sample", bytes([0, 255]) * 200, b"constant" * 13]
    events = [
        event("FILE_CREATED", {"sampleBase64": base64.b64encode(raw_samples[0]).decode()}),
        event("FILE_MODIFIED", {"sampleBase64": base64.b64encode(raw_samples[1]).decode(),
                                 "baselineEntropy": 0.0, "isCanary": False}),
        event("FILE_DELETED", {"sampleBase64": base64.b64encode(raw_samples[2]).decode()}),
        event("FILE_RENAMED", {"sampleBase64": base64.b64encode(raw_samples[3]).decode(),
                                "baselineEntropy": 4.0}),
        event("FILE_MODIFIED", {"sampleBase64": base64.b64encode(raw_samples[4]).decode(),
                                 "baselineEntropy": 1.0}),
        event("SUSPICIOUS_ACTIVITY", {"sampleBase64": base64.b64encode(raw_samples[5]).decode(),
                                       "baselineEntropy": 1.0}),
        event("FILE_MODIFIED", {"sampleBase64": base64.b64encode(raw_samples[6]).decode(),
                                 "baselineEntropy": 0.0, "isCanary": True}),
    ]
    return request(events)


class MpiWorkerTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.mpi_worker = Path(os.environ.get("RG_MPI_WORKER", DEFAULT_MPI_WORKER)).resolve()
        cls.synthetic_worker = Path(os.environ.get("RG_MPI_SYNTHETIC_WORKER", DEFAULT_SYNTHETIC_WORKER)).resolve()
        cls.cpu_worker = Path(os.environ.get("RG_CPU_WORKER", DEFAULT_CPU_WORKER)).resolve()
        if not cls.mpi_worker.is_file():
            raise RuntimeError(f"MPI worker not found: {cls.mpi_worker}")
        if not cls.cpu_worker.is_file():
            raise RuntimeError(f"CPU worker not found: {cls.cpu_worker}")
        if not cls.synthetic_worker.is_file():
            raise RuntimeError(f"synthetic MPI worker not found: {cls.synthetic_worker}")

    def mpi_command(self, ranks, executable, worker_args):
        launcher = os.environ.get("RG_MPI_LAUNCHER", "mpirun")
        launcher_args = json.loads(os.environ.get("RG_MPI_LAUNCHER_ARGS_JSON", "[]"))
        rank_flag = os.environ.get("RG_MPI_RANK_FLAG", "-np")
        command = [launcher, *launcher_args]
        if Path(launcher).name.lower().startswith("mpirun") and "--oversubscribe" not in launcher_args:
            command.append("--oversubscribe")
        command.extend([rank_flag, str(ranks), str(executable), *worker_args])
        return command

    def run_mpi(self, ranks, body, timeout=30, gpu_ranks=0):
        env = os.environ.copy()
        env["OMPI_ALLOW_RUN_AS_ROOT"] = "1"
        env["OMPI_ALLOW_RUN_AS_ROOT_CONFIRM"] = "1"
        command = self.mpi_command(ranks, self.mpi_worker, ["--json-stdin"])
        if gpu_ranks:
            command.extend(["--gpu-ranks", str(gpu_ranks)])
        return subprocess.run(command, input=body, text=True, capture_output=True,
                              timeout=timeout, env=env, check=False)

    def run_cpu(self, body, cpu_workers=None):
        command = [str(self.cpu_worker), "--json-stdin"]
        if cpu_workers is not None:
            command.extend(["--cpu-workers", str(cpu_workers)])
        return subprocess.run(command, input=body,
                              text=True, capture_output=True, timeout=30, check=False)

    def run_synthetic(self, ranks, body):
        env = os.environ.copy()
        env["OMPI_ALLOW_RUN_AS_ROOT"] = "1"
        env["OMPI_ALLOW_RUN_AS_ROOT_CONFIRM"] = "1"
        command = self.mpi_command(ranks, self.synthetic_worker, [])
        return subprocess.run(command, input=body, text=True, capture_output=True,
                              timeout=30, env=env, check=False)

    def test_rank_counts_process_disjoint_work_and_return_consistent_features(self):
        body = json.dumps(distributed_fixture(), separators=(",", ":"))
        cpu = self.run_cpu(body)
        self.assertEqual(cpu.returncode, 0, cpu.stderr)
        expected = json.loads(cpu.stdout)
        mpi_results = []
        for ranks in (1, 2, 4):
            result = self.run_mpi(ranks, body)
            self.assertEqual(result.returncode, 0, result.stderr)
            parsed = json.loads(result.stdout)
            self.assertEqual(parsed["analysisMode"], "NATIVE")
            self.assertEqual(parsed["engine"], "ransomguard-mpi-c-api-v1")
            self.assertTrue(parsed["detectionPerformed"])
            self.assertFalse(parsed["synthetic"])
            self.assertEqual(parsed["output"]["execution"]["backend"], "MPI_CPU")
            self.assertEqual(parsed["output"]["activity"], expected["output"]["activity"])
            self.assertEqual(parsed["output"]["features"], expected["output"]["features"])
            self.assertEqual(parsed["output"]["risk"], expected["output"]["risk"])
            loads = parsed["output"]["execution"]["rankWork"]
            self.assertEqual(len(loads), ranks)
            self.assertEqual(sum(row["eventCount"] for row in loads), 7)
            self.assertEqual(sum(row["sampleCount"] for row in loads), 7)
            self.assertGreater(sum(row["sampleCount"] > 0 for row in loads), 0)
            mpi_results.append(parsed)
        self.assertEqual(mpi_results[0]["output"]["features"], mpi_results[-1]["output"]["features"])

    @unittest.skipUnless(os.environ.get("RG_MPI_GPU_TEST") == "1",
                         "set RG_MPI_GPU_TEST=1 to run the real CUDA/MPI parity test")
    def test_cuda_rank_matches_cpu_reference_without_fallback(self):
        body = json.dumps(distributed_fixture(), separators=(",", ":"))
        cpu = self.run_cpu(body)
        self.assertEqual(cpu.returncode, 0, cpu.stderr)
        expected = json.loads(cpu.stdout)

        result = self.run_mpi(2, body, timeout=60, gpu_ranks=1)
        self.assertEqual(result.returncode, 0, result.stderr)
        parsed = json.loads(result.stdout)
        execution = parsed["output"]["execution"]
        self.assertEqual(execution["backend"], "MPI_CUDA")
        self.assertEqual(execution["activeGpuRanks"], 1)
        self.assertEqual(execution["rankWork"][0]["backend"], "CUDA")
        self.assertEqual(parsed["output"]["features"], expected["output"]["features"])
        self.assertEqual(parsed["output"]["activity"], expected["output"]["activity"])
        self.assertEqual(parsed["output"]["risk"], expected["output"]["risk"])

    def test_gpu_rank_count_cannot_exceed_mpi_world(self):
        body = json.dumps(request([]), separators=(",", ":"))
        result = self.run_mpi(2, body, gpu_ranks=3)
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(result.stdout.strip(), "")

    def test_native_cpu_worker_serial_and_parallel_modes_match(self):
        body = json.dumps(distributed_fixture(), separators=(",", ":"))
        serial = self.run_cpu(body, 1)
        parallel = self.run_cpu(body, 4)
        self.assertEqual(serial.returncode, 0, serial.stderr)
        self.assertEqual(parallel.returncode, 0, parallel.stderr)
        serial_result = json.loads(serial.stdout)
        parallel_result = json.loads(parallel.stdout)
        self.assertEqual(serial_result["output"]["execution"]["backend"], "CPU_SERIAL")
        self.assertEqual(parallel_result["output"]["execution"]["backend"], "CPU_PARALLEL")
        self.assertEqual(serial_result["output"]["activity"], parallel_result["output"]["activity"])
        self.assertEqual(serial_result["output"]["features"], parallel_result["output"]["features"])
        self.assertEqual(serial_result["output"]["risk"], parallel_result["output"]["risk"])

    def test_more_ranks_than_tasks_and_empty_batch(self):
        small = json.dumps(request([event("FILE_CREATED"), event("FILE_MODIFIED")]), separators=(",", ":"))
        result = self.run_mpi(4, small)
        self.assertEqual(result.returncode, 0, result.stderr)
        rows = json.loads(result.stdout)["output"]["execution"]["rankWork"]
        self.assertEqual([row["eventCount"] for row in rows], [1, 1, 0, 0])

        empty = json.dumps(request([]), separators=(",", ":"))
        result = self.run_mpi(4, empty)
        self.assertEqual(result.returncode, 0, result.stderr)
        output = json.loads(result.stdout)["output"]
        self.assertEqual(output["activity"]["sampleCount"], 0)
        self.assertEqual(output["features"], [])
        self.assertEqual(output["risk"]["score"], 0.0)

    def test_maximum_event_count_and_maximum_sample_size(self):
        events = [event("FILE_MODIFIED") for _ in range(500)]
        body = json.dumps(request(events), separators=(",", ":"))
        result = self.run_mpi(4, body)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(json.loads(result.stdout)["output"]["activity"]["modified"], 500)

        sample = bytes((index * 17) % 256 for index in range(16 * 1024))
        body = json.dumps(request([event("FILE_MODIFIED", {
            "sampleBase64": base64.b64encode(sample).decode(), "baselineEntropy": 2.0
        })]), separators=(",", ":"))
        result = self.run_mpi(2, body)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(json.loads(result.stdout)["output"]["activity"]["sampleBytes"], len(sample))

        one_byte_sample = base64.b64encode(b"x").decode()
        sampled_events = [event("FILE_MODIFIED", {"sampleBase64": one_byte_sample,
                                                      "baselineEntropy": 0.0}) for _ in range(500)]
        body = json.dumps(request(sampled_events), separators=(",", ":"))
        result = self.run_mpi(4, body)
        self.assertEqual(result.returncode, 0, result.stderr)
        result_output = json.loads(result.stdout)["output"]
        self.assertEqual(result_output["activity"]["sampleCount"], 500)
        self.assertEqual(result_output["featureCount"], 500)
        self.assertEqual(len(result_output["features"]), 128)
        self.assertTrue(result_output["featureRowsTruncated"])
        self.assertLessEqual(len(result.stdout.encode("utf-8")), 65_536)

        result = self.run_cpu(body)
        self.assertEqual(result.returncode, 0, result.stderr)
        cpu_output = json.loads(result.stdout)["output"]
        self.assertEqual(cpu_output["featureCount"], 500)
        self.assertEqual(len(cpu_output["features"]), 128)
        self.assertLessEqual(len(result.stdout.encode("utf-8")), 65_536)

    def test_invalid_requests_fail_without_a_json_success_response(self):
        invalid_inputs = [
            "{not-json}",
            "",
            json.dumps(request([event("FILE_MODIFIED", {"sampleBase64": "!!!="})])),
            json.dumps(request([event("FILE_MODIFIED")] * 501)),
        ]
        for body in invalid_inputs:
            with self.subTest(input_length=len(body)):
                result = self.run_mpi(2, body)
                self.assertNotEqual(result.returncode, 0)
                self.assertEqual(result.stdout.strip(), "")

    def test_mpi_launcher_reports_missing_worker_failure(self):
        env = os.environ.copy()
        env["OMPI_ALLOW_RUN_AS_ROOT"] = "1"
        env["OMPI_ALLOW_RUN_AS_ROOT_CONFIRM"] = "1"
        result = subprocess.run(self.mpi_command(2, "/definitely/missing/ransomguard-worker", []),
                                input="", text=True, capture_output=True, timeout=15,
                                env=env, check=False)
        self.assertNotEqual(result.returncode, 0)

    def test_previous_mpi_synthetic_mode_remains_separate(self):
        body = json.dumps(request([event("FILE_MODIFIED")]), separators=(",", ":"))
        result = self.run_synthetic(2, body)
        self.assertEqual(result.returncode, 0, result.stderr)
        response = json.loads(result.stdout)
        self.assertEqual(response["analysisMode"], "SIMULATED")
        self.assertEqual(response["engine"], "mpi-entropy")
        self.assertFalse(response["detectionPerformed"])
        self.assertTrue(response["synthetic"])


if __name__ == "__main__":
    unittest.main()
