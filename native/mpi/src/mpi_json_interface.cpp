#include <iostream>
#include <vector>
#include <cmath>
#include <string>
#include <mpi.h>
#include <nlohmann/json.hpp>

using namespace std;
using json = nlohmann::json;

const int SAMPLE_SIZE = 100000;
const int MAX_EVENTS = 256;
const int MAX_INPUT_SIZE = 1024 * 1024;

double calculateEntropy(const vector<int>& data) {
    int frequency[256] = {0};

    for (int value : data) {
        frequency[value]++;
    }

    double entropy = 0.0;
    int total = data.size();

    for (int i = 0; i < 256; i++) {
        if (frequency[i] > 0) {
            double probability = (double)frequency[i] / total;
            entropy -= probability * log2(probability);
        }
    }

    return entropy;
}

int main(int argc, char** argv) {
    MPI_Init(&argc, &argv);

    int rank, size;
    MPI_Comm_rank(MPI_COMM_WORLD, &rank);
    MPI_Comm_size(MPI_COMM_WORLD, &size);

    string input;

    if (rank == 0) {
        getline(cin, input);
    }

    int inputLength = static_cast<int>(input.size());

    MPI_Bcast(&inputLength, 1, MPI_INT, 0, MPI_COMM_WORLD);

    if (inputLength <= 0 || inputLength > MAX_INPUT_SIZE) {
        if (rank == 0) {
            cerr << "Invalid request size" << endl;
        }
        MPI_Finalize();
        return 1;
    }

    if (rank != 0) {
        input.resize(inputLength);
    }

    MPI_Bcast(input.data(), inputLength, MPI_CHAR, 0, MPI_COMM_WORLD);

    int validRequest = 1;
    int totalTasks = 0;

    if (rank == 0) {
        try {
            json request = json::parse(input);

            if (request.at("schemaVersion").get<int>() != 1 ||
                request.at("messageType").get<string>() != "ANALYSIS_REQUEST" ||
                !request.at("events").is_array()) {
                throw runtime_error("Unsupported analysis request");
            }

            totalTasks = static_cast<int>(request["events"].size());

            if (totalTasks > MAX_EVENTS) {
                throw runtime_error("Too many events in request");
            }
        }
        catch (const exception& e) {
            cerr << "Invalid analysis request: " << e.what() << endl;
            validRequest = 0;
        }
    }

    MPI_Bcast(&validRequest, 1, MPI_INT, 0, MPI_COMM_WORLD);

    if (!validRequest) {
        MPI_Finalize();
        return 2;
    }

    MPI_Bcast(&totalTasks, 1, MPI_INT, 0, MPI_COMM_WORLD);

    double start = MPI_Wtime();

    double localEntropy = 0.0;
    int localTasks = 0;

    for (int task = rank; task < totalTasks; task += size) {
        vector<int> sample(SAMPLE_SIZE);

        for (int i = 0; i < SAMPLE_SIZE; i++) {
            sample[i] = (i * 7 + 13 + task) % 256;
        }

        localEntropy += calculateEntropy(sample);
        localTasks++;
    }

    double totalEntropy = 0.0;
    int processedTasks = 0;

    MPI_Reduce(&localEntropy, &totalEntropy, 1,
               MPI_DOUBLE, MPI_SUM, 0, MPI_COMM_WORLD);

    MPI_Reduce(&localTasks, &processedTasks, 1,
               MPI_INT, MPI_SUM, 0, MPI_COMM_WORLD);

    double localTime = MPI_Wtime() - start;
    double executionTime = 0.0;

    MPI_Reduce(&localTime, &executionTime, 1,
               MPI_DOUBLE, MPI_MAX, 0, MPI_COMM_WORLD);

    if (rank == 0) {
        json output = {
            {"classification", "SYNTHETIC_SIMULATION"},
            {"inputEventCount", totalTasks},
            {"processedTasks", processedTasks},
            {"combinedEntropy", totalEntropy},
            {"mpiProcesses", size},
            {"executionTimeSeconds", executionTime},
            {"message",
             "Synthetic MPI entropy workload only. Endpoint file contents were not analyzed and no ransomware detection was performed."}
        };

        json response = {
            {"schemaVersion", 1},
            {"analysisMode", "SIMULATED"},
            {"engine", "mpi-entropy"},
            {"detectionPerformed", false},
            {"synthetic", true},
            {"output", output}
        };

        cout << response.dump() << endl;
    }

    MPI_Finalize();
    return 0;
}
