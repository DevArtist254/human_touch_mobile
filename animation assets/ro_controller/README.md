# RO controller asset structure

Developer scaffold for the ROC-2315 inspired digital twin. Folders and planned filenames only; no finished SVGs or animations are included. LED colors and master frames are proposed app conventions. Verify actual equipment signals and flushing configuration before integration.

## base
- controller_base.svg
- controller_blank_display.svg
## display
- digits_0_to_9.svg
- decimal_point.svg
- display_codes.svg
## indicators
- led_off.svg
- led_green.svg
- led_red.svg
- led_amber.svg
## process
- pump_m1.svg
- pump_m2.svg
- inlet_valve.svg
- flush_valve.svg
- ro_membrane.svg
- tank_level.svg
## frames
- F00_power_off.svg
- F01_standby.svg
- F02_startup_flushing.svg
- F03_water_production.svg
- F04_low_feed_water.svg
- F05_low_pressure.svg
- F06_high_pressure.svg
- F07_high_conductivity.svg
- F08_tank_full.svg
- F09_shutdown_flushing.svg
- F10_interval_flushing.svg
- F11_pressure_recovery.svg
- F12_pressure_lockout.svg
- F13_cell_setting.svg
## animations
- led_blink.json
- pump_running.json
- water_flow.json
- tank_filling.json
## config
- controller_states.json
- indicator_positions.json