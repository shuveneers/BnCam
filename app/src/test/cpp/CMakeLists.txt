cmake_minimum_required(VERSION 3.22)
project(BnCamPhysicalNoiseTests LANGUAGES CXX)
enable_testing()
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
find_package(Python3 REQUIRED COMPONENTS Interpreter)
foreach(test IN ITEMS AdaptiveNoiseAuthorityTest PhysicalNoisePropagationTest PhysicalNoisePixelIdentityTest
        PhysicalChromaDenoiseTest PhysicalLumaDenoiseTest ResidualDetailTest PhysicalNoiseNativeContractTest
        RawCfaLevelMappingTest PhysicalFilterOwnershipTest PhysicalNoiseNeuralConditioningContractTest
        RawSensorNeuralConditioningParityTest RawGreenSplitPolicyTest RawResidualCfaPedestalPolicyTest
        RawStatisticsTest RawDispatchTest CaptureNoiseReliability ObserverOutputTest SpectraTemporalFusionTest
        IndependentNoiseMapsTest MultiscaleNoiseTest RawColorTest ChromaReconstructionTest)
    add_executable(${test} ${test}.cpp)
    target_include_directories(${test} PRIVATE "${CMAKE_CURRENT_BINARY_DIR}" "${CMAKE_CURRENT_SOURCE_DIR}/../../main/cpp")
    # Assertions remain enabled in release test builds.
    if(MSVC)
        target_compile_options(${test} PRIVATE /UNDEBUG)
    else()
        target_compile_options(${test} PRIVATE -UNDEBUG)
    endif()
    add_test(NAME ${test} COMMAND ${test})
endforeach()
add_test(NAME PhysicalModelIsolationSourceTest COMMAND "${Python3_EXECUTABLE}"
    "${CMAKE_CURRENT_SOURCE_DIR}/PhysicalModelIsolationSourceTest.py")
