package meteordevelopment.meteorclient.gui.widgets.pressable;

import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.gui.widgets.WWidget;
import net.minecraft.client.gui.Click;

import static org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_LEFT;
import static org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_RIGHT;

public abstract class WPressable extends WWidget {
    public Runnable action;
    public Runnable actionRight;

    protected boolean pressed;

    @Override
    public boolean onMouseClicked(Click click, boolean doubled) {
        if (mouseOver && (click.button() == GLFW_MOUSE_BUTTON_LEFT || click.button() == GLFW_MOUSE_BUTTON_RIGHT)) pressed = true;
        return pressed;
    }

    @Override
    public boolean onMouseReleased(Click click) {
        if (pressed) {
            int button = click.button();

            // Play click / right-click sounds for any pressable widget
            if (button == GLFW_MOUSE_BUTTON_RIGHT) {
                MeteorClient.playSound(MeteorClient.SOUND_RCLICK, 1.0F);
            } else if (button == GLFW_MOUSE_BUTTON_LEFT) {
                MeteorClient.playSound(MeteorClient.SOUND_CLICK, 1.0F);
            }

            onPressed(button);

            if (button == GLFW_MOUSE_BUTTON_RIGHT) {
                if (actionRight != null) actionRight.run();
                else if (action != null) action.run();
            } else {
                if (action != null) action.run();
            }

            pressed = false;
        }

        return false;
    }

    protected void onPressed(int button) {}
}
